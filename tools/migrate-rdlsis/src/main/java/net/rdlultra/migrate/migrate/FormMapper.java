package net.rdlultra.migrate.migrate;

import net.rdlultra.migrate.Json;
import net.rdlultra.migrate.Text;
import net.rdlultra.migrate.catalog.Catalog.FieldDef;
import net.rdlultra.migrate.catalog.Catalog.FormDef;
import net.rdlultra.migrate.catalog.Validator;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns one rdl-sis form entry (category + free-form JSON) into an Ultra form payload for a record
 * type of the shipped catalogue, validates it with the ported Ultra validator and splits it into
 * core values and {@code extra}. Every source key ends up either mapped, intentionally dropped,
 * or reported — never silently lost.
 */
final class FormMapper {

    record Result(String recordType, FormDef form, Map<String, Object> data, Validator.Split split,
                  List<String> missingRequired, Map<String, Object> relation) {
    }

    private final Ctx ctx;

    FormMapper(Ctx ctx) {
        this.ctx = ctx;
    }

    /** @return null when the entry cannot become a record of any type (reported). */
    @SuppressWarnings("unchecked")
    Result map(String category, Map<String, Object> rule, Map<String, Object> data, String oldId, UUID owner) {
        String type = (String) rule.get("type");
        Map<String, Object> set = new LinkedHashMap<>();
        if (rule.get("set") instanceof Map<?, ?> s) {
            set.putAll((Map<String, Object>) s);
        }
        Map<String, Object> fieldOverrides = new LinkedHashMap<>();
        if (rule.get("fields") instanceof Map<?, ?> f) {
            fieldOverrides.putAll((Map<String, Object>) f);
        }
        Set<String> consumed = new HashSet<>();
        Json.list(rule.get("consumes")).forEach(x -> consumed.add(String.valueOf(x)));
        for (Object ro : Json.list(rule.get("routes"))) {
            Map<String, Object> r = Json.cast(ro);
            String field = (String) r.get("field");
            if (matches(data.get(field), Json.list(r.get("contains")))) {
                type = (String) r.get("type");
                set = new LinkedHashMap<>(r.get("set") instanceof Map<?, ?> rs ? (Map<String, Object>) rs : Map.of());
                if (r.get("fields") instanceof Map<?, ?> rf) {
                    fieldOverrides.putAll((Map<String, Object>) rf);
                }
                consumed.add(field);
                ctx.issues.info("form_entry", oldId, field, "ROUTED", category + " → " + type);
                break;
            }
        }
        FormDef form = ctx.catalog.form(type);
        if (form == null) {
            ctx.issues.unmappable("form_entry", oldId, "category", "RECORD_TYPE_NOT_IN_CATALOG", category + " → " + type);
            return null;
        }
        Map<String, String> fieldMap = fieldMap(form, fieldOverrides);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        Set<String> drop = new HashSet<>(ctx.mapping.globalDrop);
        Json.list(rule.get("drop")).forEach(x -> drop.add(String.valueOf(x)));
        Map<String, Object> relation = null;
        if (rule.get("relation") instanceof Map<?, ?> rel) {
            String rf = String.valueOf(rel.get("field"));
            consumed.add(rf);
            if (!Values.isEmpty(data.get(rf))) {
                relation = Map.of("kind", rel.get("kind"), "target", data.get(rf));
            }
        }
        for (Map.Entry<String, Object> e : data.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (Values.isEmpty(v) || consumed.contains(k) || k.startsWith("_")) {
                continue;
            }
            if (drop.contains(k)) {
                ctx.issues.dropped("form_entry", oldId, k, "INTENTIONALLY_DROPPED_KATALOG_5", v);
                continue;
            }
            String target = fieldMap.containsKey(k) ? fieldMap.get(k) : form.field(k) != null ? k : null;
            if (target == null) {
                ctx.issues.unmappable("form_entry", oldId, k, "UNMAPPED_FIELD", v);
                continue;
            }
            String key = target.contains(".") ? target.substring(0, target.indexOf('.')) : target;
            FieldDef fd = form.field(key);
            if (fd == null) {
                ctx.issues.unmappable("form_entry", oldId, k, "UNMAPPED_FIELD", v);
                continue;
            }
            if ("contributors".equals(fd.type())) {
                continue; // built by the caller (owner linking needs the person)
            }
            Object converted = convert(fd, v, oldId, k);
            if (converted == null) {
                continue;
            }
            raw.put(key, v);
            if (target.endsWith(".start") || target.endsWith(".end")) {
                Map<String, Object> range = (Map<String, Object>) out.computeIfAbsent(key, x -> new LinkedHashMap<>());
                range.put(target.endsWith(".start") ? "start" : "end", converted);
            } else if ("date_range".equals(fd.type())) {
                Map<String, Object> range = (Map<String, Object>) out.computeIfAbsent(key, x -> new LinkedHashMap<>());
                range.put("start", converted);
            } else {
                out.putIfAbsent(key, converted);
            }
        }
        // category-specific composites
        if (Boolean.TRUE.equals(rule.get("dateFromYearMonth"))) {
            Integer month = month(data.get("month"));
            Integer year = Values.year(data.get("year"));
            if (month != null && year != null) {
                out.put("publication_date", String.format(java.util.Locale.ROOT, "%04d-%02d", year, month));
            }
        }
        if (rule.get("periodMonthFrom") instanceof String mk && out.get("period") instanceof Map<?, ?> p
                && p.get("start") instanceof String s && s.length() == 4) {
            Integer month = month(data.get(mk));
            if (month != null) {
                ((Map<String, Object>) p).put("start", s + String.format(java.util.Locale.ROOT, "-%02d", month));
            }
        }
        if (rule.get("titleFrom") instanceof String tf && !out.containsKey("title") && !Values.isEmpty(data.get(tf))) {
            out.put("title", Values.localized(data.get(tf), ctx.settings.locale));
        }
        for (Map.Entry<String, Object> e : set.entrySet()) {
            if (form.field(e.getKey()) != null) {
                out.put(e.getKey(), e.getValue());
            }
        }
        // a date_range without start but with end is invalid in Ultra; move end to start (single-date entries)
        for (FieldDef fd : form.fields()) {
            if ("date_range".equals(fd.type()) && out.get(fd.key()) instanceof Map<?, ?> r && r.get("start") == null && r.get("end") != null) {
                ((Map<String, Object>) r).put("start", r.get("end"));
                ((Map<String, Object>) r).remove("end");
            }
        }
        return new Result(type, form, out, null, List.of(), relation == null ? null : new LinkedHashMap<>(relation));
    }

    /** Validates, removes invalid values (reported with the raw value) and splits core/extra. */
    Result validate(Result r, String oldId, Map<String, Object> rawData) {
        Map<String, Object> data = new LinkedHashMap<>(r.data());
        List<String> missing = new ArrayList<>();
        Validator.Outcome o = null;
        for (int pass = 0; pass < 10; pass++) {
            o = ctx.validator.validate(r.form().fields(), data);
            boolean removed = false;
            missing.clear();
            for (Validator.FieldError e : o.errors()) {
                String top = e.path().replaceAll("[.\\[].*$", "");
                if ("required".equals(e.code()) && !data.containsKey(top)) {
                    missing.add(e.path());
                    continue;
                }
                if (data.containsKey(top)) {
                    ctx.issues.unmappable("form_entry", oldId, top, "INVALID_" + e.code().toUpperCase(java.util.Locale.ROOT),
                            rawData != null && rawData.containsKey(top) ? rawData.get(top) : data.get(top));
                    data.remove(top);
                    removed = true;
                }
            }
            if (!removed) {
                break;
            }
        }
        for (String m : missing) {
            ctx.issues.incomplete("form_entry", oldId, m, "REQUIRED_FIELD_MISSING");
        }
        Validator.Split split = Validator.split(r.form().fields(), o.normalized());
        return new Result(r.recordType(), r.form(), data, split, List.copyOf(missing), r.relation());
    }

    private static boolean matches(Object v, List<Object> keywords) {
        for (String label : Values.labels(v)) {
            String k = " " + Text.key(label) + " ";
            for (Object kw : keywords) {
                if (k.contains(" " + Text.key(String.valueOf(kw)))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Inverted catalogue yoksisMapping (new → old) overlaid with the category's old → new overrides. */
    private Map<String, String> fieldMap(FormDef form, Map<String, Object> overrides) {
        Map<String, String> m = new LinkedHashMap<>();
        form.yoksisFields().forEach((newKey, oldSpec) -> {
            FieldDef fd = form.field(newKey);
            if (oldSpec.contains("/")) {
                String[] parts = oldSpec.split("/");
                if (fd != null && "date_range".equals(fd.type())) {
                    m.putIfAbsent(parts[0], newKey + ".start");
                    if (!"month".equals(parts[1])) {
                        m.putIfAbsent(parts[1], newKey + ".end");
                    }
                }
            } else if (fd != null && "date_range".equals(fd.type())) {
                m.putIfAbsent(oldSpec, newKey + ".start");
            } else {
                m.putIfAbsent(oldSpec, newKey);
            }
        });
        overrides.forEach((oldKey, newKey) -> {
            if (newKey == null) {
                m.remove(oldKey);
                m.put(oldKey, null);
            } else {
                m.put(oldKey, newKey.toString());
            }
        });
        m.values().removeIf(java.util.Objects::isNull);
        return m;
    }

    private static Integer month(Object v) {
        Integer n = Values.integer(v);
        if (n != null) {
            return n >= 1 && n <= 12 ? n : null;
        }
        String t = Values.text(v, "en");
        if (t == null) {
            return null;
        }
        String k = Text.key(t);
        String[][] names = {{"january", "ocak"}, {"february", "subat"}, {"march", "mart"}, {"april", "nisan"}, {"may", "mayis"},
                {"june", "haziran"}, {"july", "temmuz"}, {"august", "agustos"}, {"september", "eylul"}, {"october", "ekim"},
                {"november", "kasim"}, {"december", "aralik"}};
        for (int i = 0; i < names.length; i++) {
            if (k.startsWith(names[i][0]) || k.startsWith(names[i][1])) {
                return i + 1;
            }
        }
        return null;
    }

    /** Value conversion per Ultra field type; null = not convertible (already reported). */
    Object convert(FieldDef fd, Object v, String oldId, String oldKey) {
        String locale = ctx.settings.locale;
        Object out = switch (fd.type()) {
            case "localized_text" -> Values.localized(v, locale);
            case "text", "textarea" -> Values.text(v, locale);
            case "number" -> Values.number(v);
            case "boolean" -> {
                Boolean b = Values.bool(v);
                if (b == null && "invited".equals(fd.key())) {
                    // presentation_type: oral / poster / invited speaker
                    b = Values.labels(v).stream().anyMatch(l -> Text.key(l).contains("davetli") || Text.key(l).contains("invited"));
                }
                yield b;
            }
            case "url" -> {
                String t = Values.text(v, "en");
                yield t != null && t.matches("(?i)^https?://\\S+$") ? t : null;
            }
            case "date" -> Values.date(v);
            case "date_range" -> Values.date(v);
            case "year" -> Values.year(v);
            case "academic_year" -> academicYear(v);
            case "money" -> {
                Values.Money m = Values.money(v);
                if (m == null) {
                    ctx.issues.unmappable("form_entry", oldId, oldKey, "MONEY_NOT_STRUCTURED", v);
                    yield null;
                }
                yield Map.of("amount", m.amount(), "currency", m.currency());
            }
            case "doi" -> Text.normalizeDoi(Values.text(v, "en")).orElse(null);
            case "isbn", "issn", "orcid", "email" -> Values.text(v, "en");
            case "ref" -> ref(fd, v, oldId, oldKey);
            case "tags" -> Values.tags(v);
            case "sdg" -> Values.sdgs(v);
            default -> null;
        };
        if (out == null && !"money".equals(fd.type()) && !"ref".equals(fd.type())) {
            ctx.issues.unmappable("form_entry", oldId, oldKey, "VALUE_NOT_CONVERTIBLE_TO_" + fd.type().toUpperCase(java.util.Locale.ROOT), v);
        }
        if (out instanceof List<?> l && l.isEmpty()) {
            return null;
        }
        return out;
    }

    private Object ref(FieldDef fd, Object v, String oldId, String oldKey) {
        if (fd.multiple()) {
            List<String> codes = new ArrayList<>();
            List<Object> items = v instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>(List.of(v));
            for (Object item : items) {
                String c = Values.code(ctx, fd.list(), item);
                if (c == null) {
                    ctx.issues.unmappable("form_entry", oldId, oldKey, "REF_VALUE_UNMATCHED:" + fd.list(), item);
                } else if (!codes.contains(c)) {
                    codes.add(c);
                }
            }
            return codes.isEmpty() ? null : codes;
        }
        if (v instanceof List<?> l && l.size() == 1) {
            v = l.getFirst();
        }
        String c = Values.code(ctx, fd.list(), v);
        if (c == null) {
            ctx.issues.unmappable("form_entry", oldId, oldKey, "REF_VALUE_UNMATCHED:" + fd.list(), v);
        }
        return c;
    }

    private static String academicYear(Object v) {
        String t = Values.text(v, "en");
        if (t == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{4})\\s*[-/–]\\s*(\\d{2,4})$").matcher(t.strip());
        if (!m.matches()) {
            return null;
        }
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        if (m.group(2).length() == 2) {
            b = a / 100 * 100 + b;
        }
        return a + "-" + b;
    }

    // ------------------------------------------------------------------ contributors

    record Contributor(String name, UUID personId, String orcid, boolean corresponding, String role) {
    }

    /**
     * rdl-sis author lists: arrays of {name, userId, orcid} / strings, or a comma-joined string (split
     * exactly as rdl-sis' own AuthorSearchInput did). The owner is linked by userId, ORCID or a
     * name-variant match, or appended when absent (reported).
     */
    List<Contributor> contributors(Object raw, UUID owner, String ownerOrcid, String oldId, String role) {
        List<Contributor> out = new ArrayList<>();
        if (raw instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    String name = Values.text(m.get("name") != null ? m.get("name") : m.get("fullName"), "tr");
                    if (name == null) {
                        continue;
                    }
                    UUID pid = null;
                    Object uid = m.get("userId") != null ? m.get("userId") : m.get("user_id");
                    if (uid != null) {
                        try {
                            pid = UUID.fromString(uid.toString());
                        } catch (IllegalArgumentException ignored) {
                            ctx.issues.warning("form_entry", oldId, "authors.userId", "INVALID_USER_ID", uid, null);
                        }
                    }
                    if (pid != null && !ctx.persons.contains(pid)) {
                        pid = null;
                    }
                    String orcid = m.get("orcid") instanceof String s && !s.isBlank() ? Text.normalizeOrcid(s) : null;
                    if (orcid != null && !Text.isValidOrcid(orcid)) {
                        ctx.issues.warning("form_entry", oldId, "authors.orcid", "CONTRIBUTOR_ORCID_INVALID", orcid, "dropped");
                        orcid = null;
                    }
                    out.add(new Contributor(Text.trimTo(name, 500), pid, orcid,
                            Boolean.TRUE.equals(m.get("isCorresponding")) || Boolean.TRUE.equals(m.get("corresponding")), null));
                } else {
                    String name = Values.text(o, "tr");
                    if (name != null) {
                        out.add(new Contributor(Text.trimTo(name, 500), null, null, false, null));
                    }
                }
            }
        } else if (raw != null) {
            String s = Values.text(raw, "tr");
            if (s != null) {
                String[] parts = s.split(",");
                if (parts.length > 1) {
                    ctx.issues.warning("form_entry", oldId, "authors", "AUTHOR_STRING_SPLIT_AS_RDLSIS", s,
                            "comma-split like rdl-sis did; check names of the form 'Family, G.'");
                }
                for (String p : parts) {
                    if (!p.isBlank()) {
                        out.add(new Contributor(Text.trimTo(p.strip(), 500), null, null, false, null));
                    }
                }
            }
        }
        // owner linking
        if (owner != null && out.stream().noneMatch(c -> owner.equals(c.personId()))) {
            int idx = -1;
            for (int i = 0; i < out.size() && idx < 0; i++) {
                if (ownerOrcid != null && ownerOrcid.equals(out.get(i).orcid()) && out.get(i).personId() == null) {
                    idx = i;
                }
            }
            if (idx < 0) {
                idx = nameMatch(out, owner);
            }
            if (idx >= 0) {
                Contributor c = out.get(idx);
                out.set(idx, new Contributor(c.name(), owner, c.orcid(), c.corresponding(), role));
            } else {
                out.add(new Contributor(ctx.personName.getOrDefault(owner, "—"), owner, ownerOrcid, false, role));
                if (raw != null) {
                    ctx.issues.warning("form_entry", oldId, "authors", "OWNER_ADDED_TO_AUTHOR_LIST",
                            ctx.personName.get(owner), "owner not found in the author list; appended at the end");
                }
            }
        }
        // the same person twice (userId + name match) → keep first
        Set<UUID> seen = new HashSet<>();
        List<Contributor> dedup = new ArrayList<>();
        for (Contributor c : out) {
            if (c.personId() != null && !seen.add(c.personId())) {
                dedup.add(new Contributor(c.name(), null, c.orcid(), c.corresponding(), c.role()));
            } else {
                dedup.add(c);
            }
        }
        return dedup;
    }

    /** Unique contributor whose folded name equals one of the person's name variants. */
    int nameMatch(List<Contributor> list, UUID person) {
        String[] n = ctx.personNames.get(person);
        if (n == null) {
            return -1;
        }
        Set<String> variants = new HashSet<>();
        variants.add(Text.key(n[0] + " " + n[1]));
        Text.nameVariants(n[0], n[1]).forEach(v -> variants.add(Text.key(v)));
        int hit = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).personId() == null && variants.contains(Text.key(list.get(i).name()))) {
                if (hit >= 0) {
                    return -1;
                }
                hit = i;
            }
        }
        return hit;
    }

    static List<Map<String, Object>> asFormContributors(List<Contributor> list) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Contributor c : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name());
            if (c.personId() != null) {
                m.put("personId", c.personId().toString());
            }
            if (c.orcid() != null) {
                m.put("orcid", c.orcid());
            }
            if (c.role() != null) {
                m.put("role", c.role());
            }
            if (c.corresponding()) {
                m.put("corresponding", true);
            }
            out.add(m);
        }
        return out;
    }
}
