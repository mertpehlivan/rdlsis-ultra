package net.rdlultra.reference.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

interface RefListRepository extends JpaRepository<RefList, String> {
}

interface RefItemRepository extends JpaRepository<RefItem, UUID> {

    @Query("select i from RefItem i where i.listCode = :list and i.deletedAt is null")
    List<RefItem> findByList(@Param("list") String list);

    @Query("select i from RefItem i where i.listCode = :list and i.code = :code and i.deletedAt is null")
    Optional<RefItem> find(@Param("list") String list, @Param("code") String code);
}

/**
 * Lists are small and read constantly: cached per list in memory, evicted locally on write and
 * expired after 60 s so other replicas converge without coordination.
 */
@Service
@Transactional(readOnly = true)
class ReferenceService implements ReferenceData, net.rdlultra.reference.ReferenceAdmin {

    private final RefListRepository lists;
    private final RefItemRepository items;
    private final AuditLog audit;
    private static final long TTL_MILLIS = 60_000;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(List<Item> items, long loadedAt) {
    }

    ReferenceService(RefListRepository lists, RefItemRepository items, AuditLog audit) {
        this.lists = lists;
        this.items = items;
        this.audit = audit;
    }

    @Override
    public Optional<Item> item(String listCode, String code) {
        return all(listCode).stream().filter(i -> i.code().equals(code)).findFirst();
    }

    @Override
    public List<Item> items(String listCode) {
        return all(listCode).stream().filter(Item::active).toList();
    }

    @Override
    public void requireActive(String listCode, String code) {
        if (code == null || !exists(listCode, code)) {
            throw new DomainException.Invalid("unknown_reference", listCode + ":" + code);
        }
    }

    List<Item> all(String listCode) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(listCode);
        if (c == null || now - c.loadedAt() > TTL_MILLIS) {
            c = new Cached(items.findByList(listCode).stream()
                    .map(RefItem::toItem)
                    .sorted(Comparator.comparingInt(Item::sortOrder).thenComparing(Item::code))
                    .toList(), now);
            cache.put(listCode, c);
        }
        return c.items();
    }

    List<RefList> lists() {
        return lists.findAll().stream().sorted(Comparator.comparing(RefList::getCode)).toList();
    }

    @Transactional
    RefList createList(String code, LocalizedText name, LocalizedText description, boolean hierarchical) {
        if (lists.existsById(code)) {
            throw new DomainException.Conflict("list_exists", code);
        }
        RefList l = lists.save(new RefList(code, name, description, hierarchical));
        audit.record(AuditEntry.of("ref.list_create", "RefList", code));
        return l;
    }

    /**
     * Security review (identifier URL templates): {@code meta.url} (e.g. {@code https://orcid.org/{v}}) is rendered as a
     * link on public pages — only absolute http(s) templates are accepted (no javascript:, data:, protocol-relative).
     */
    static void checkUrlTemplates(Map<String, Object> meta) {
        if (meta == null) {
            return;
        }
        for (String key : List.of("url", "urlTemplate", "landingUrl")) {
            Object v = meta.get(key);
            if (v != null && !(v instanceof String s && s.matches("(?i)^https?://[^\\s/]+.*") && !s.contains("<"))) {
                throw new DomainException.Invalid("invalid_url_template", key);
            }
        }
    }

    @Transactional
    Item upsertItem(String listCode, String code, String parentCode, int sortOrder, boolean active, String region,
                    LocalizedText labels, Map<String, Object> meta, List<String> requiredLocales) {
        RefList list = lists.findById(listCode).orElseThrow(() -> new DomainException.NotFound("RefList", listCode));
        if (!labels.hasAll(requiredLocales)) {
            throw new DomainException.Invalid("missing_required_translation", "labels");
        }
        if (parentCode != null && (!list.isHierarchical() || items.find(listCode, parentCode).isEmpty())) {
            throw new DomainException.Invalid("invalid_parent", parentCode);
        }
        checkUrlTemplates(meta);
        RefItem item = items.find(listCode, code).orElseGet(() -> new RefItem(listCode, code));
        boolean created = item.isNew();
        Item before = created ? null : item.toItem();
        item.update(parentCode, sortOrder, active, region, labels, meta);
        items.save(item);
        cache.remove(listCode);
        audit.record(AuditEntry.of(created ? "ref.item_create" : "ref.item_update", "RefItem", listCode + "/" + code)
                .withChanges(before == null ? Map.of("after", item.toItem())
                        : Map.of("before", before, "after", item.toItem())));
        return item.toItem();
    }

    /** Soft delete; codes already used by records keep resolving via the inactive history. */
    @Transactional
    void deactivate(String listCode, String code) {
        RefItem item = items.find(listCode, code).orElseThrow(() -> new DomainException.NotFound("RefItem", code));
        Item i = item.toItem();
        item.update(i.parentCode(), i.sortOrder(), false, i.region(), i.labels(), i.meta());
        cache.remove(listCode);
        audit.record(AuditEntry.of("ref.item_deactivate", "RefItem", listCode + "/" + code));
    }

    @Override
    public boolean listExists(String listCode) {
        return lists.existsById(listCode);
    }

    @Override
    @Transactional
    public void ensureList(String listCode, LocalizedText name, boolean hierarchical) {
        if (!lists.existsById(listCode)) {
            createList(listCode, name, null, hierarchical);
        }
    }

    @Override
    @Transactional
    public Item upsert(String listCode, String code, String parentCode, int sortOrder, boolean active, String region,
                       LocalizedText labels, Map<String, Object> meta) {
        return upsertItem(listCode, code, parentCode, sortOrder, active, region, labels, meta, List.of());
    }

    void evict(String listCode) {
        cache.remove(listCode);
    }

    @Transactional
    void markDeleted(String listCode, String code) {
        items.find(listCode, code).ifPresent(i -> i.markDeleted(Instant.now()));
        cache.remove(listCode);
    }
}
