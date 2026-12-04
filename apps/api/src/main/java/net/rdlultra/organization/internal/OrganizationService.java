package net.rdlultra.organization.internal;

import net.rdlultra.access.UnitHierarchy;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.organization.OrgDirectory;
import net.rdlultra.organization.UnitEvents;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.domain.Locales;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.text.Slugs;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

interface UnitLineageRepository extends JpaRepository<UnitLineage, UUID> {
}

@Service
@Transactional(readOnly = true)
class OrganizationService implements OrgDirectory, UnitHierarchy {

    static final String UNIT_TYPE_LIST = "unit_type";

    private final OrgUnitRepository units;
    private final UnitLineageRepository lineage;
    private final ReferenceData reference;
    private final InstitutionInfo institution;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrganizationService(OrgUnitRepository units, UnitLineageRepository lineage, ReferenceData reference,
                        InstitutionInfo institution, AuditLog audit, ApplicationEventPublisher events, Clock clock) {
        this.units = units;
        this.lineage = lineage;
        this.reference = reference;
        this.institution = institution;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    record UnitData(LocalizedText name, LocalizedText shortName, String code, int sortOrder, String yoksisId,
                    String website, String email, LocalDate validFrom) {
    }

    // ------------------------------------------------------------------ queries (OrgDirectory)

    @Override
    public Optional<Unit> find(UUID unitId) {
        return units.findById(unitId).filter(u -> !u.isDeleted()).map(u -> u.toView(today()));
    }

    @Override
    public List<Unit> ancestorsInclusive(UUID unitId) {
        List<Unit> chain = new ArrayList<>();
        Optional<OrgUnit> cur = units.findById(unitId);
        while (cur.isPresent()) {
            chain.addFirst(cur.get().toView(today()));
            UUID parent = cur.get().getParentId();
            cur = parent == null ? Optional.empty() : units.findById(parent);
        }
        return chain;
    }

    @Override
    public List<UUID> subtreeIds(UUID unitId) {
        return units.findById(unitId).map(u -> units.subtreeIds(u.getPath())).orElse(List.of());
    }

    @Override
    public boolean isWithin(UUID unitId, UUID rootId) {
        return unitId.equals(rootId) || units.isWithin(unitId, rootId);
    }

    List<OrgUnit> all() {
        return units.findAllActive();
    }

    OrgUnit load(UUID id) {
        return units.findById(id).filter(u -> !u.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("OrgUnit", id));
    }

    /** U1: an active unit with the same (folded, default-locale) name already exists under the same parent. */
    static class DuplicateUnit extends DomainException.Conflict {
        final UUID existingId;

        DuplicateUnit(UUID existingId) {
            super("duplicate_unit", "A unit with this name already exists under the same parent");
            this.existingId = existingId;
        }
    }

    /** Folded default-locale name: case, Turkish/Azerbaijani letters, diacritics and punctuation are ignored. */
    String nameKey(LocalizedText name) {
        String locale = institution.current().map(InstitutionInfo.Institution::defaultLocale).orElse(Locales.TR);
        return Slugs.fold(name.resolve(locale)).replaceAll("[^a-z0-9]+", " ").strip();
    }

    private void requireUniqueName(UUID parentId, String key, UUID self) {
        units.findSibling(parentId == null ? null : parentId.toString(), key, self == null ? new UUID(0, 0) : self)
                .stream().findFirst().ifPresent(existing -> {
                    throw new DuplicateUnit(existing);
                });
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    OrgUnit create(String unitType, UUID parentId, UnitData data) {
        ReferenceData.Item type = reference.item(UNIT_TYPE_LIST, unitType).filter(ReferenceData.Item::active)
                .orElseThrow(() -> new DomainException.Invalid("unknown_reference", "unit_type:" + unitType));
        checkTranslations(data.name());
        OrgUnit parent = null;
        if (parentId == null) {
            if (!type.metaFlag("root") || units.rootExists()) {
                throw new DomainException.Invalid("invalid_root", "Exactly one root unit of a root type is allowed");
            }
        } else {
            parent = load(parentId);
            if (type.metaFlag("root")) {
                throw new DomainException.Invalid("root_type_must_be_root", unitType);
            }
        }
        String key = nameKey(data.name());
        requireUniqueName(parentId, key, null);
        OrgUnit u = new OrgUnit(unitType, data.name(), uniqueSlug(data.name(), null));
        u.setNameKey(key);
        u.placeUnder(parent);
        u.update(data.name(), data.shortName(), data.code(), data.sortOrder(), blank(data.yoksisId()),
                data.website(), data.email(), data.validFrom());
        units.save(u);
        audit.record(AuditEntry.of("unit.create", "OrgUnit", u.getId())
                .withChanges(Map.of("name", data.name(), "type", unitType, "parent", String.valueOf(parentId))));
        events.publishEvent(new UnitEvents.UnitChanged(u.getId()));
        return u;
    }

    @Transactional
    OrgUnit update(UUID id, long expectedVersion, UnitData data) {
        OrgUnit u = load(id);
        if (u.getVersion() != expectedVersion) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        checkTranslations(data.name());
        LocalizedText before = u.getName();
        String key = nameKey(data.name());
        if (u.getValidTo() == null) {
            requireUniqueName(u.getParentId(), key, id);
        }
        u.setNameKey(key);
        u.update(data.name(), data.shortName(), data.code(), data.sortOrder(), blank(data.yoksisId()),
                data.website(), data.email(), data.validFrom());
        String newSlug = uniqueSlug(data.name(), id);
        boolean slugChanged = !newSlug.equals(u.getSlug());
        if (slugChanged) {
            String oldSlug = u.getSlug();
            u.changeSlug(newSlug);
            events.publishEvent(new UnitEvents.UnitSlugChanged(id, oldSlug, newSlug));
        }
        audit.record(AuditEntry.of("unit.update", "OrgUnit", id)
                .withChanges(Map.of("name", List.of(before, data.name()))));
        events.publishEvent(new UnitEvents.UnitChanged(id));
        return u;
    }

    @Transactional
    void move(UUID id, UUID newParentId, String reason) {
        OrgUnit u = load(id);
        OrgUnit newParent = load(newParentId);
        if (id.equals(newParentId) || isWithin(newParentId, id)) {
            throw new DomainException.Invalid("move_creates_cycle", "A unit cannot be moved under its own subtree");
        }
        if (u.getValidTo() == null) {
            requireUniqueName(newParentId, u.getNameKey() == null ? nameKey(u.getName()) : u.getNameKey(), id);
        }
        String oldPath = u.getPath();
        UUID oldParent = u.getParentId();
        u.placeUnder(newParent);
        units.flush();
        units.rebaseDescendants(oldPath, u.getPath());
        audit.record(AuditEntry.of("unit.move", "OrgUnit", id)
                .withChanges(Map.of("parent", List.of(String.valueOf(oldParent), newParentId.toString())))
                .withReason(reason));
        events.publishEvent(new UnitEvents.UnitChanged(id));
    }

    @Transactional
    void deactivate(UUID id, LocalDate lastDay, String reason) {
        OrgUnit u = load(id);
        boolean activeChildren = units.findAllActive().stream()
                .anyMatch(c -> id.equals(c.getParentId()) && c.activeOn(lastDay.plusDays(1)));
        if (activeChildren) {
            throw new DomainException.Conflict("has_active_children", "Deactivate or move the sub-units first");
        }
        u.deactivate(lastDay);
        audit.record(AuditEntry.of("unit.deactivate", "OrgUnit", id)
                .withChanges(Map.of("validTo", lastDay.toString())).withReason(reason));
        events.publishEvent(new UnitEvents.UnitChanged(id));
    }

    /**
     * Merges source into target: sub-units move to target, a lineage record is written, the source
     * is closed the day before the effective date, and memberships are transferred by consumers.
     */
    @Transactional
    void merge(UUID sourceId, UUID targetId, LocalDate effectiveDate, String note) {
        if (sourceId.equals(targetId) || isWithin(targetId, sourceId)) {
            throw new DomainException.Invalid("invalid_merge", "Target cannot be the source or inside it");
        }
        OrgUnit source = load(sourceId);
        OrgUnit target = load(targetId);
        for (OrgUnit child : units.findAllActive()) {
            if (sourceId.equals(child.getParentId())) {
                if (child.getValidTo() == null) {
                    requireUniqueName(targetId, child.getNameKey() == null ? nameKey(child.getName()) : child.getNameKey(),
                            child.getId());
                }
                String old = child.getPath();
                child.placeUnder(target);
                units.flush();
                units.rebaseDescendants(old, child.getPath());
            }
        }
        source.deactivate(effectiveDate.minusDays(1));
        lineage.save(new UnitLineage(sourceId, targetId, UnitLineage.Kind.MERGE, effectiveDate, note,
                CurrentUser.id().orElse(null)));
        audit.record(AuditEntry.of("unit.merge", "OrgUnit", sourceId)
                .withChanges(Map.of("target", targetId.toString(), "effective", effectiveDate.toString()))
                .withReason(note));
        events.publishEvent(new UnitEvents.UnitsMerged(sourceId, targetId, effectiveDate));
        events.publishEvent(new UnitEvents.UnitChanged(sourceId));
        events.publishEvent(new UnitEvents.UnitChanged(target.getId()));
    }

    // ------------------------------------------------------------------ helpers

    private void checkTranslations(LocalizedText name) {
        List<String> required = institution.current().map(InstitutionInfo.Institution::requiredLocales)
                .orElse(List.of(Locales.TR));
        if (name == null || !name.hasAll(required)) {
            throw new DomainException.Invalid("missing_required_translation", "name");
        }
    }

    private String uniqueSlug(LocalizedText name, UUID self) {
        String locale = institution.current().map(InstitutionInfo.Institution::defaultLocale).orElse(Locales.TR);
        String base = Slugs.slugify(name.resolve(locale), 120);
        String candidate = base;
        for (int i = 2; ; i++) {
            Optional<OrgUnit> clash = units.findBySlug(candidate);
            if (clash.isEmpty() || clash.get().getId().equals(self)) {
                return candidate;
            }
            candidate = base + "-" + i;
        }
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
