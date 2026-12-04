package net.rdlultra.migrate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Everything the migration could not carry over verbatim. Nothing is dropped silently: each
 * value that is not written to Ultra produces an entry with the rdl-sis entity id, the field, a
 * reason code and the raw value.
 *
 * <p>Severity: {@code UNMAPPABLE} — value not migrated; {@code INCOMPLETE} — record migrated but a
 * field Ultra requires is missing (data-completion task); {@code DROPPED} — intentionally not
 * migrated by a documented decision; {@code WARNING} — migrated with an adjustment; {@code INFO}.
 */
public final class Issues {

    public enum Severity { UNMAPPABLE, INCOMPLETE, DROPPED, CONFLICT, WARNING, INFO }

    public record Issue(String phase, String entity, String oldId, String field, String code, Severity severity,
                        String raw, String detail) {
    }

    private final List<Issue> all = Collections.synchronizedList(new ArrayList<>());
    private String phase = "";

    public void phase(String p) {
        this.phase = p;
    }

    public void add(String entity, Object oldId, String field, String code, Severity severity, Object raw, String detail) {
        String r = raw == null ? null : raw instanceof String s ? s : Json.write(raw);
        if (r != null && r.length() > 4000) {
            r = r.substring(0, 4000) + "…";
        }
        all.add(new Issue(phase, entity, oldId == null ? null : oldId.toString(), field, code, severity, r, detail));
    }

    public void unmappable(String entity, Object oldId, String field, String code, Object raw) {
        add(entity, oldId, field, code, Severity.UNMAPPABLE, raw, null);
    }

    public void incomplete(String entity, Object oldId, String field, String code) {
        add(entity, oldId, field, code, Severity.INCOMPLETE, null, null);
    }

    public void dropped(String entity, Object oldId, String field, String code, Object raw) {
        add(entity, oldId, field, code, Severity.DROPPED, raw, null);
    }

    public void warning(String entity, Object oldId, String field, String code, Object raw, String detail) {
        add(entity, oldId, field, code, Severity.WARNING, raw, detail);
    }

    public void info(String entity, Object oldId, String field, String code, String detail) {
        add(entity, oldId, field, code, Severity.INFO, null, detail);
    }

    public List<Issue> all() {
        synchronized (all) {
            return List.copyOf(all);
        }
    }

    /** "SEVERITY code" → count, sorted. */
    public Map<String, Integer> summary() {
        Map<String, Integer> m = new TreeMap<>();
        for (Issue i : all()) {
            m.merge(i.severity() + " " + i.entity() + " " + i.code(), 1, Integer::sum);
        }
        return m;
    }

    public long count(Severity s) {
        return all().stream().filter(i -> i.severity() == s).count();
    }

    public boolean has(String entity, String oldId, String code) {
        return all().stream().anyMatch(i -> entity.equals(i.entity()) && oldId.equals(i.oldId()) && code.equals(i.code()));
    }
}
