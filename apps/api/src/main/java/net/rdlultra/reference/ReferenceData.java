package net.rdlultra.reference;

import net.rdlultra.shared.domain.LocalizedText;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Public API: admin-editable code lists. Modules persist codes and resolve labels at read time
 * (rdl-sis persisted label objects, so renaming a label orphaned data).
 */
public interface ReferenceData {

    Optional<Item> item(String listCode, String code);

    /** Active items of a list, sorted. */
    List<Item> items(String listCode);

    default boolean exists(String listCode, String code) {
        return item(listCode, code).filter(Item::active).isPresent();
    }

    /** Throws {@code DomainException.Invalid("unknown_reference")} if the code is not an active item. */
    void requireActive(String listCode, String code);

    record Item(String listCode, String code, String parentCode, int sortOrder, boolean active, String region,
                LocalizedText labels, Map<String, Object> meta) {

        public Optional<String> metaString(String key) {
            Object v = meta.get(key);
            return v == null ? Optional.empty() : Optional.of(v.toString());
        }

        @SuppressWarnings("unchecked")
        public List<String> metaList(String key) {
            Object v = meta.get(key);
            return v instanceof List<?> l ? (List<String>) l : List.of();
        }

        public boolean metaFlag(String key) {
            return Boolean.TRUE.equals(meta.get(key));
        }
    }
}
