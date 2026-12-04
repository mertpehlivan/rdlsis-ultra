package net.rdlultra.ingestion.internal;

import net.rdlultra.scholarly.PublicationIngest.SourceAuthor;
import net.rdlultra.scholarly.PublicationIngest.SourceMetric;
import net.rdlultra.scholarly.PublicationIngest.SourcePublication;
import net.rdlultra.scholarly.PublicationIngest.SourceQuartile;
import net.rdlultra.shared.text.Identifiers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Maps one MAW /publications item (schema_version 1) to the scholarly ingest model, applying the
 * rules of spec/maw-metrik-semantigi.md. Pure function — unit-tested against contract fixtures.
 */
final class MawPublicationMapper {

    record Mapped(SourcePublication publication, boolean active, String exclusion, boolean ownerFlagged) {
    }

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("article", "core:article"), Map.entry("review", "core:review"),
            Map.entry("conference_paper", "core:conference_paper"), Map.entry("book", "core:book"),
            Map.entry("book_chapter", "core:book_chapter"), Map.entry("editorial", "core:editorial"),
            Map.entry("letter", "core:letter"), Map.entry("erratum", "core:corrigendum"),
            Map.entry("data_paper", "core:dataset"), Map.entry("preprint", "core:preprint"),
            Map.entry("thesis", "core:thesis"), Map.entry("other", "core:other"));

    /**
     * MAW work types that are not publications: kept out of the publication module (never routed to the
     * {@code core:other_publication} fallback) and recorded as "excluded by rule" so the MAW reconciliation
     * explains the difference. Patents belong to the intellectual-property module (record type {@code core:patent});
     * the researcher enters them there (katalog.md §6, maw-contract.md §4).
     */
    static final Map<String, String> NOT_PUBLICATIONS = Map.of("patent", "patent_ip_domain");

    /** WoS edition → reference "index" code (V7). Order = tier. */
    private static final Map<String, String> WOS_INDEX = Map.of(
            "SCI-EXPANDED", "wos:sci_e", "SSCI", "wos:ssci", "A&HCI", "wos:ahci", "ESCI", "wos:esci",
            "CPCI-S", "wos:cpci_s", "CPCI-SSH", "wos:cpci_ssh", "BKCI-S", "wos:bkci_s", "BKCI-SSH", "wos:bkci_ssh");

    /** Most open first: used to collapse WoS' comma-joined, duplicated oa strings. */
    private static final List<String> OA_ORDER = List.of("gold", "diamond", "hybrid", "bronze", "green", "closed");

    private MawPublicationMapper() {
    }

    @SuppressWarnings("unchecked")
    static Mapped map(Map<String, Object> item) {
        boolean active = !Boolean.FALSE.equals(item.get("active"));
        String title = str(item.get("title"));
        List<Map<String, Object>> sources = list(item.get("sources"));
        List<String> activeSources = ((List<Object>) item.getOrDefault("active_sources", List.of())).stream()
                .map(String::valueOf).toList();
        String doi = Identifiers.normalizeDoi(str(item.get("doi"))).orElse(null);

        String mawType = str(item.get("type"));
        String exclusion = null;
        if (mawType != null && NOT_PUBLICATIONS.containsKey(mawType)) {
            exclusion = NOT_PUBLICATIONS.get(mawType);
        } else if (mawType != null && !TYPES.containsKey(mawType)) {
            exclusion = "unmapped_maw_type"; // a type MAW added later: reported, never guessed into other_publication
        } else if (title == null || title.isBlank()) {
            exclusion = "no_title";
        } else if (!activeSources.isEmpty() && activeSources.stream().allMatch("SCHOLAR"::equals)) {
            exclusion = "scholar_only";
        } else if (!activeSources.isEmpty() && activeSources.stream().allMatch("ORCID"::equals) && doi == null) {
            exclusion = "orcid_only_without_doi";
        }

        String language = language(str(item.get("language")));
        Map<String, Object> titleMap = new LinkedHashMap<>();
        String lang = language == null ? "und" : language;
        titleMap.put("lang", lang);
        titleMap.put(lang, title == null ? "—" : title.strip());
        Map<String, Object> abstractMap = null;
        if (str(item.get("abstract")) != null) {
            abstractMap = new LinkedHashMap<>(Map.of("lang", lang, lang, str(item.get("abstract"))));
        }

        String type = TYPES.getOrDefault(mawType, "core:other");
        Integer authorCount = integer(item.get("author_count"));
        if ("core:thesis".equals(type) && authorCount != null && authorCount > 1) {
            type = "core:other"; // a multi-author "thesis" is not an authored thesis (KARAR-26)
        }

        String wosUt = null;
        String scopusEid = null;
        String openalex = null;
        Set<String> indexes = new LinkedHashSet<>();
        List<SourceMetric> metrics = new ArrayList<>();
        for (Map<String, Object> s : sources) {
            String src = str(s.get("source"));
            String ext = str(s.get("external_id"));
            Integer citations = integer(s.get("citations"));
            List<String> editions = ((List<Object>) s.getOrDefault("citation_indexes", List.of())).stream()
                    .map(String::valueOf).toList();
            if ("WOS".equals(src)) {
                boolean core = !editions.isEmpty() || (ext != null && ext.startsWith("WOS:"));
                if (!core) {
                    citations = null; // non-Core / Publons-only record: WoS Core count unknown, not 0 (§2)
                } else if (wosUt == null && ext != null && ext.startsWith("WOS:")) {
                    wosUt = ext;
                }
                editions.forEach(e -> {
                    String code = WOS_INDEX.get(e);
                    if (code != null) {
                        indexes.add(code);
                    }
                });
            } else if ("SCOPUS".equals(src) && ext != null && ext.startsWith("2-s2.0-")) {
                scopusEid = scopusEid == null ? ext : scopusEid;
            } else if ("OPENALEX".equals(src) && ext != null) {
                openalex = openalex == null ? ext.replaceFirst("^https?://openalex\\.org/", "") : openalex;
            }
            Map<Integer, Integer> byYear = yearly(item.get("citations_by_year"), src);
            metrics.add(new SourceMetric(src, ext, citations, integer(s.get("citations_alt")),
                    activeSources.contains(src), instant(s.get("last_seen_at")), byYear));
        }
        if (activeSources.contains("SCOPUS")) {
            indexes.add("core:scopus");
        }
        if (activeSources.contains("TRDIZIN")) {
            indexes.add("tr:trdizin");
        }
        if (str(item.get("pmid")) != null) {
            indexes.add("core:pubmed");
        }

        List<SourceQuartile> quartiles = new ArrayList<>();
        if (item.get("quartiles") instanceof Map<?, ?> q) {
            for (Map.Entry<?, ?> e : q.entrySet()) {
                if (e.getValue() instanceof Map<?, ?> qm && !qm.isEmpty()) {
                    quartiles.add(new SourceQuartile(String.valueOf(e.getKey()), str(qm.get("best_quartile")),
                            integer(qm.get("metric_year")), integer(qm.get("pub_year")),
                            Boolean.TRUE.equals(qm.get("is_proxy_year")), decimal(qm.get("value"))));
                }
            }
        }

        List<SourceAuthor> authors = new ArrayList<>();
        boolean ownerFlagged = false;
        for (Map<String, Object> a : list(item.get("authors"))) {
            boolean owner = Boolean.TRUE.equals(a.get("is_owner"));
            ownerFlagged |= owner;
            String orcid = str(a.get("orcid"));
            authors.add(new SourceAuthor(str(a.get("name")), integer(a.get("position")),
                    orcid == null ? null : Identifiers.normalizeOrcid(orcid), Boolean.TRUE.equals(a.get("is_corresponding")),
                    str(a.get("affiliation")), owner));
        }
        if (!ownerFlagged && integer(item.get("owner_position")) != null) {
            int pos = integer(item.get("owner_position"));
            List<SourceAuthor> fixed = new ArrayList<>();
            for (SourceAuthor a : authors) {
                boolean owner = a.position() != null && a.position() == pos;
                ownerFlagged |= owner;
                fixed.add(new SourceAuthor(a.name(), a.position(), a.orcid(), a.corresponding(), a.affiliation(), owner));
            }
            authors = fixed;
        }

        List<Integer> sdgs = list(item.get("sdgs")).stream().map(s -> integer(s.get("no")))
                .filter(n -> n != null && n >= 1 && n <= 17).distinct().sorted().toList();
        Map<String, Object> venue = item.get("venue") instanceof Map<?, ?> v ? (Map<String, Object>) v : Map.of();
        String issn = str(venue.get("issn_l"));
        if (issn == null && venue.get("issns") instanceof List<?> l && !l.isEmpty()) {
            issn = String.valueOf(l.getFirst());
        }

        SourcePublication sp = new SourcePublication(
                longValue(item.get("publication_id")), type, titleMap, integer(item.get("year")),
                date(str(item.get("pub_date"))), str(venue.get("name")), str(item.get("volume")), str(item.get("issue")),
                str(item.get("pages")), language, doi, wosUt, scopusEid, str(item.get("pmid")), openalex, null,
                issn != null && Identifiers.isValidIssn(issn) ? Identifiers.normalizeIssn(issn) : null, abstractMap,
                keywords(item.get("keywords")), openAccess(str(item.get("oa_status"))), str(item.get("oa_url")),
                Boolean.TRUE.equals(item.get("is_retracted")), sdgs, decimal(item.get("fwci")),
                decimal(item.get("citation_percentile")), authors, metrics, quartiles, List.copyOf(indexes),
                authorCount != null && authorCount > 0 ? authorCount : null, countries(item.get("countries")));
        return new Mapped(sp, active, exclusion, ownerFlagged);
    }

    /**
     * Structured countries of the work (MAW delivers them for OpenAlex records only): ISO alpha-2 strings or
     * objects with a code; anything else is ignored. Empty → null (unknown, not "domestic").
     */
    static List<String> countries(Object raw) {
        if (!(raw instanceof List<?> l)) {
            return null;
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object o : l) {
            Object v = o instanceof Map<?, ?> m ? (m.get("code") != null ? m.get("code") : m.get("country_code")) : o;
            if (v != null && v.toString().strip().matches("^[A-Za-z]{2}$")) {
                out.add(v.toString().strip().toUpperCase(Locale.ROOT));
            }
        }
        return out.isEmpty() ? null : List.copyOf(out);
    }

    /** Normalised open-access code (V7 open_access_status list) or null when unknown/"open" unspecified. */
    static String openAccess(String raw) {
        if (raw == null) {
            return null;
        }
        Set<String> parts = new LinkedHashSet<>();
        for (String p : raw.toLowerCase(Locale.ROOT).split("[,;]")) {
            String t = p.strip().replace("_submitted", "").replace("_published", "").replace("_accepted", "");
            if (!t.isEmpty()) {
                parts.add(t);
            }
        }
        for (String o : OA_ORDER) {
            if (parts.contains(o)) {
                return "core:" + o;
            }
        }
        return null;
    }

    /** ISO 639-1 code from either a code ("tr") or WoS-style English names ("English, Turkish" → first). */
    static String language(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String first = raw.split(",")[0].strip();
        if (first.length() == 2) {
            return first.toLowerCase(Locale.ROOT);
        }
        for (String code : Locale.getISOLanguages()) {
            if (Locale.of(code).getDisplayLanguage(Locale.ENGLISH).equalsIgnoreCase(first)) {
                return code;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, Integer> yearly(Object byYear, String source) {
        if (!(byYear instanceof Map<?, ?> all) || !(all.get(source) instanceof Map<?, ?> m)) {
            return Map.of();
        }
        Map<Integer, Integer> out = new LinkedHashMap<>();
        ((Map<Object, Object>) m).forEach((y, n) -> {
            Integer year = integer(y);
            Integer count = integer(n);
            int maxYear = java.time.Year.now().getValue();
            if (year != null && count != null && year >= 1900 && year <= maxYear) {
                out.put(year, count); // future/invalid years dropped (YearlyStatsSanitizer rules)
            }
        });
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<String> keywords(Object v) {
        if (!(v instanceof List<?> l)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : l) {
            String s = String.valueOf(o).strip();
            if (!s.isEmpty() && out.stream().noneMatch(x -> x.equalsIgnoreCase(s))) {
                out.add(s);
            }
        }
        return out;
    }

    private static String date(String raw) {
        if (raw == null) {
            return null;
        }
        String d = raw.length() > 10 ? raw.substring(0, 10) : raw;
        return d.matches("\\d{4}(-\\d{2}(-\\d{2})?)?") ? d : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object v) {
        return v instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    static Integer integer(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v)).intValue();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Long longValue(Object v) {
        return v == null ? null : Long.valueOf(String.valueOf(v));
    }

    static BigDecimal decimal(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Instant instant(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v);
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            try {
                return java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC);
            } catch (java.time.format.DateTimeParseException e2) {
                return null;
            }
        }
    }
}
