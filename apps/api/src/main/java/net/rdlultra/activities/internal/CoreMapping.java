package net.rdlultra.activities.internal;

import net.rdlultra.records.CoreKind;
import net.rdlultra.shared.json.Json;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bidirectional mapping between validated core values (by core field name) and typed columns,
 * per {@link CoreKind}. The participants list (contributors/inventors/recipients) is handled by the
 * service, not here.
 */
final class CoreMapping {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    /** Core field that holds the participant list for kinds that have one. */
    static String participantsField(CoreKind kind) {
        return switch (kind) {
            case PROJECT -> "participants";
            case INTELLECTUAL_PROPERTY -> "inventors";
            case AWARD -> "recipients";
            default -> null;
        };
    }

    private CoreMapping() {
    }

    @SuppressWarnings("unchecked")
    static void apply(CvRecord r, Map<String, Object> c) {
        r.title = c.get("title") == null ? null : Json.write(c.get("title"));
        r.sdgs = c.get("sdgs") == null ? new Short[0]
                : ((List<Integer>) c.get("sdgs")).stream().map(Integer::shortValue).toArray(Short[]::new);
        if (c.get("period") instanceof Map<?, ?> p) {
            r.periodStart = (String) p.get("start");
            r.periodEnd = (String) p.get("end");
            r.periodOngoing = Boolean.TRUE.equals(p.get("ongoing"));
        } else {
            r.periodStart = null;
            r.periodEnd = null;
            r.periodOngoing = false;
        }
        r.roleCode = (String) c.get("role");
        r.scopeCode = (String) c.get("scope");
        r.statusCode = (String) c.get("status");
        r.institution = (String) c.get("institution");
        r.countryCode = (String) c.get("country");
        switch (r.coreKind) {
            case PROJECT -> {
                r.subType = (String) c.get("project_type");
                r.funder = (String) c.get("funder");
                r.funderRor = (String) c.get("funder_ror");
                r.programmeCode = (String) c.get("programme");
                r.grantNumber = (String) c.get("grant_number");
                money(r, c.get("budget"));
            }
            case INTELLECTUAL_PROPERTY -> {
                r.subType = (String) c.get("ip_type");
                r.officeCode = (String) c.get("office");
                r.applicationNumber = (String) c.get("application_number");
                r.applicationDate = (String) c.get("application_date");
                r.registrationNumber = (String) c.get("registration_number");
                r.registrationDate = (String) c.get("registration_date");
            }
            case SUPERVISION -> {
                r.studentName = (String) c.get("student_name");
                r.title = c.get("thesis_title") == null ? null : Json.write(c.get("thesis_title"));
                r.subType = (String) c.get("degree_level");
                r.advisorRole = (String) c.get("advisor_role");
                r.internalStudent = (Boolean) c.get("internal_student");
            }
            case TEACHING -> {
                r.title = c.get("course_name") == null ? null : Json.write(c.get("course_name"));
                r.courseCode = (String) c.get("course_code");
                r.academicYear = (String) c.get("academic_year");
                r.semesterCode = (String) c.get("semester");
                r.subType = (String) c.get("level");
                r.weeklyTheoryHours = decimal(c.get("weekly_theory_hours"));
                r.weeklyPracticeHours = decimal(c.get("weekly_practice_hours"));
                r.studentCount = c.get("student_count") == null ? null : ((Number) c.get("student_count")).intValue();
            }
            case AWARD -> {
                r.subType = (String) c.get("award_type");
                r.grantor = (String) c.get("grantor");
                r.eventDate = (String) c.get("date");
                money(r, c.get("amount"));
            }
            case ACTIVITY -> {
                // generic columns above cover the ACTIVITY core
            }
            case PUBLICATION -> throw new IllegalArgumentException("Publications are stored by the scholarly module");
        }
    }

    static Map<String, Object> read(CvRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        Object title = r.title == null ? null : Json.read(r.title, MAP);
        m.put("sdgs", Arrays.stream(r.sdgs).map(Short::intValue).toList());
        if (r.periodStart != null) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("start", r.periodStart);
            p.put("end", r.periodEnd);
            p.put("ongoing", r.periodOngoing);
            m.put("period", p);
        }
        m.put("role", r.roleCode);
        m.put("scope", r.scopeCode);
        m.put("status", r.statusCode);
        m.put("institution", r.institution);
        m.put("country", r.countryCode);
        switch (r.coreKind) {
            case PROJECT -> {
                m.put("title", title);
                m.put("project_type", r.subType);
                m.put("funder", r.funder);
                m.put("funder_ror", r.funderRor);
                m.put("programme", r.programmeCode);
                m.put("grant_number", r.grantNumber);
                m.put("budget", moneyOut(r));
            }
            case INTELLECTUAL_PROPERTY -> {
                m.put("title", title);
                m.put("ip_type", r.subType);
                m.put("office", r.officeCode);
                m.put("application_number", r.applicationNumber);
                m.put("application_date", r.applicationDate);
                m.put("registration_number", r.registrationNumber);
                m.put("registration_date", r.registrationDate);
            }
            case SUPERVISION -> {
                m.put("thesis_title", title);
                m.put("student_name", r.studentName);
                m.put("degree_level", r.subType);
                m.put("advisor_role", r.advisorRole);
                m.put("internal_student", r.internalStudent);
            }
            case TEACHING -> {
                m.put("course_name", title);
                m.put("course_code", r.courseCode);
                m.put("academic_year", r.academicYear);
                m.put("semester", r.semesterCode);
                m.put("level", r.subType);
                m.put("weekly_theory_hours", r.weeklyTheoryHours);
                m.put("weekly_practice_hours", r.weeklyPracticeHours);
                m.put("student_count", r.studentCount);
            }
            case AWARD -> {
                m.put("title", title);
                m.put("award_type", r.subType);
                m.put("grantor", r.grantor);
                m.put("date", r.eventDate);
                m.put("amount", moneyOut(r));
            }
            case ACTIVITY -> m.put("title", title);
            case PUBLICATION -> {
            }
        }
        m.values().removeIf(java.util.Objects::isNull);
        return m;
    }

    private static void money(CvRecord r, Object v) {
        if (v instanceof Map<?, ?> mm) {
            r.amount = new BigDecimal((String) mm.get("amount"));
            r.currency = (String) mm.get("currency");
        } else {
            r.amount = null;
            r.currency = null;
        }
    }

    private static Map<String, Object> moneyOut(CvRecord r) {
        return r.amount == null ? null : Map.of("amount", r.amount.toPlainString(), "currency", r.currency);
    }

    private static BigDecimal decimal(Object v) {
        return v == null ? null : new BigDecimal(v.toString());
    }
}
