package net.rdlultra.reference;

import net.rdlultra.shared.domain.LocalizedText;

import java.util.Map;

/** Public write API for reference data (used by package import and catalogue installation). */
public interface ReferenceAdmin {

    boolean listExists(String listCode);

    void ensureList(String listCode, LocalizedText name, boolean hierarchical);

    ReferenceData.Item upsert(String listCode, String code, String parentCode, int sortOrder, boolean active,
                              String region, LocalizedText labels, Map<String, Object> meta);
}
