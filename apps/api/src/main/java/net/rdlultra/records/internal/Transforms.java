package net.rdlultra.records.internal;

import net.rdlultra.records.FormSchema;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.records.RecordForms.FieldError;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Data migration between form versions (PLAN §7.3). Incompatible changes must be covered by an
 * explicit transform, otherwise publishing is blocked — no silent data loss.
 */
final class Transforms {

    /** rename: from→to · map: field values old→new · default: fill missing · drop: delete key. */
    record Op(String op, String from, String to, String field, Map<String, Object> mapping, Object value) {
    }

    private Transforms() {
    }

    static UnaryOperator<Map<String, Object>> compile(List<Op> ops) {
        return data -> {
            Map<String, Object> d = new LinkedHashMap<>(data);
            for (Op op : ops) {
                switch (op.op()) {
                    case "rename" -> {
                        if (d.containsKey(op.from())) {
                            d.put(op.to(), d.remove(op.from()));
                        }
                    }
                    case "map" -> {
                        Object v = d.get(op.field());
                        if (v instanceof List<?> l) {
                            d.put(op.field(), l.stream().map(x -> op.mapping().getOrDefault(String.valueOf(x), x)).toList());
                        } else if (v != null && op.mapping().containsKey(String.valueOf(v))) {
                            d.put(op.field(), op.mapping().get(String.valueOf(v)));
                        }
                    }
                    case "default" -> d.putIfAbsent(op.field(), op.value());
                    case "drop" -> d.remove(op.field());
                    default -> throw new IllegalArgumentException("Unknown transform op: " + op.op());
                }
            }
            return d;
        };
    }

    /**
     * Compatibility analysis between the published and the draft schema (extra fields only; core
     * fields are locked by the schema validator).
     *
     * @return problems that the provided transforms do not resolve
     */
    static List<FieldError> uncovered(FormSchema published, FormSchema draft, List<Op> ops) {
        List<FieldError> problems = new ArrayList<>();
        Map<String, FieldDef> before = published.byKey();
        Map<String, FieldDef> after = draft.byKey();
        Set<String> renamedFrom = ops.stream().filter(o -> "rename".equals(o.op())).map(Op::from).collect(Collectors.toSet());
        Set<String> dropped = ops.stream().filter(o -> "drop".equals(o.op())).map(Op::field).collect(Collectors.toSet());
        Set<String> mapped = ops.stream().filter(o -> "map".equals(o.op())).map(Op::field).collect(Collectors.toSet());
        Set<String> defaulted = ops.stream().filter(o -> "default".equals(o.op())).map(Op::field).collect(Collectors.toSet());
        for (FieldDef old : before.values()) {
            FieldDef now = after.get(old.key());
            if (now == null) {
                if (!renamedFrom.contains(old.key()) && !dropped.contains(old.key())) {
                    problems.add(new FieldError(old.key(), "removed_without_transform"));
                }
                continue;
            }
            if (now.type() != old.type()) {
                problems.add(new FieldError(old.key(), "type_changed"));
            }
            if (!Objects.equals(now.list(), old.list()) && !mapped.contains(old.key())) {
                problems.add(new FieldError(old.key(), "list_changed_without_map"));
            }
            if (now.required() && !old.required() && !defaulted.contains(old.key()) && !formSupplied(now)) {
                problems.add(new FieldError(old.key(), "now_required_without_default"));
            }
            // a new or changed fixed value would reject the stored values of existing records on their next save
            // (the field is hidden in the UI, so the user could not correct it): extra values must be mapped first;
            // transforms never touch core columns, so a core field can only be fixed in a type's first version
            if (now.fixedValue() != null && !Objects.equals(now.fixedValue(), old.fixedValue())
                    && (now.core() != null || (!mapped.contains(old.key()) && !dropped.contains(old.key())))) {
                problems.add(new FieldError(old.key(), "fixed_value_without_map"));
            }
        }
        for (FieldDef added : after.values()) {
            if (!before.containsKey(added.key()) && added.required() && !defaulted.contains(added.key())
                    && !formSupplied(added)
                    && ops.stream().noneMatch(o -> "rename".equals(o.op()) && added.key().equals(o.to()))) {
                problems.add(new FieldError(added.key(), "new_required_without_default"));
            }
        }
        return problems;
    }

    /** The form itself fills the field ({@code default} / {@code fixedValue}), so old records stay valid. */
    private static boolean formSupplied(FieldDef f) {
        return f.defaultValue() != null || f.fixedValue() != null;
    }
}
