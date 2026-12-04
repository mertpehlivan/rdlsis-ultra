package net.rdlultra.analytics.internal;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * R-ARS-03 academic CV. The record lists come from registry metric drills with a person filter (E3 career set
 * for works) supplied by the caller-aware {@code lists} function; this class only reads bibliographic details for
 * those works and formats them. Citation styles are a documented built-in formatter (APA 7 and Chicago
 * author-date) — a CSL processor (citeproc-java) needs a JavaScript engine and was not added.
 */
final class AcademicCv {

    /** Formats: institution (thematic order) or YÖK-like (YÖK akademik özgeçmiş headings). */
    enum Format { INSTITUTION, YOK }

    enum Style { APA, CHICAGO }

    private AcademicCv() {
    }

    static ReportDoc build(JdbcTemplate jdbc, UUID person, Format format, Style style, String locale, ReportDoc doc,
                           Function<String, List<Map<String, Object>>> lists) {
        String l = locale;
        Map<String, Object> p = jdbc.queryForMap("SELECT given_name, family_name, email, website FROM person WHERE id = ?", person);
        doc.header.put(ReportDoc.t(l, "Ad Soyad", "Name", "Ad Soyad"), p.get("given_name") + " " + p.get("family_name"));
        List<String> ids = jdbc.queryForList("SELECT upper(scheme) || ': ' || value FROM person_identifier WHERE person_id = ? "
                + "AND deleted_at IS NULL ORDER BY scheme", String.class, person);
        doc.header.put(ReportDoc.t(l, "Tanımlayıcılar", "Identifiers", "İdentifikatorlar"), String.join("; ", ids));
        doc.header.put(ReportDoc.t(l, "Atıf biçimi", "Citation style", "İstinad üslubu"),
                style == Style.APA ? "APA 7" : "Chicago (author-date)");

        List<String> education = jdbc.queryForList("""
                SELECT coalesce(r.labels->>?, r.labels->>'en', d.level_code) || coalesce(', ' || d.field, '')
                  || coalesce(', ' || d.institution_name, '') || coalesce(' (' || d.country_code || ')', '') || coalesce(', ' || d.year, '')
                FROM degree d LEFT JOIN ref_item r ON r.list_code = 'degree_level' AND r.code = d.level_code AND r.deleted_at IS NULL
                WHERE d.person_id = ? AND d.deleted_at IS NULL ORDER BY d.year DESC NULLS LAST""", String.class, l, person);
        List<String> titles = jdbc.queryForList("""
                SELECT coalesce(r.labels->>?, r.labels->>'en', t.title_code) || coalesce(', ' || t.conferred_on, '') || coalesce(', ' || t.field, '')
                FROM academic_title_award t LEFT JOIN ref_item r ON r.list_code = 'academic_title' AND r.code = t.title_code AND r.deleted_at IS NULL
                WHERE t.person_id = ? AND t.deleted_at IS NULL ORDER BY t.conferred_on DESC NULLS LAST""", String.class, l, person);
        List<String> appointments = jdbc.queryForList("""
                SELECT coalesce(r.labels->>?, r.labels->>'en', a.position_code) || ', ' || coalesce(u.name->>?, u.name->>'en', '')
                  || ', ' || a.start_date || ' – ' || coalesce(a.end_date::text, '')
                FROM admin_appointment a LEFT JOIN ref_item r ON r.list_code = 'admin_position' AND r.code = a.position_code AND r.deleted_at IS NULL
                LEFT JOIN org_unit u ON u.id = a.unit_id WHERE a.person_id = ? AND a.deleted_at IS NULL ORDER BY a.start_date DESC""",
                String.class, l, l, person);
        List<String> languages = jdbc.queryForList("""
                SELECT ls.language_code || CASE WHEN ls.native THEN ' (native)' ELSE coalesce(' ' || greatest(ls.reading, ls.writing,
                  ls.speaking, ls.listening), '') END || coalesce(', ' || ls.exam_code || ' ' || coalesce(ls.exam_score, ''), '')
                FROM language_skill ls WHERE ls.person_id = ? AND ls.deleted_at IS NULL ORDER BY ls.native DESC, ls.language_code""",
                String.class, person);

        List<Map<String, Object>> works = works(jdbc, lists.apply("pub.count"), l);
        List<String> projects = records(lists.apply("prj.started"), l);
        List<String> ip = records(lists.apply("ip.total"), l);
        List<String> awards = records(lists.apply("award.count"), l);
        List<String> theses = records(lists.apply("sup.graduated"), l);
        List<String> activities = records(lists.apply("act.total"), l);

        if (format == Format.YOK) {
            text(doc, ReportDoc.t(l, "1. Öğrenim Durumu", "1. Education", "1. Təhsil"), education);
            text(doc, ReportDoc.t(l, "2. Akademik Unvanlar", "2. Academic titles", "2. Elmi adlar"), titles);
            text(doc, ReportDoc.t(l, "3. Yönetilen Yüksek Lisans ve Doktora Tezleri", "3. Theses supervised", "3. Rəhbərlik edilən dissertasiyalar"), theses);
            text(doc, ReportDoc.t(l, "4. Yayınlar", "4. Publications", "4. Nəşrlər"), List.of());
            text(doc, ReportDoc.t(l, "A. Uluslararası hakemli dergilerde yayımlanan makaleler", "A. Articles in international peer-reviewed journals",
                    "A. Beynəlxalq resenziyalı jurnallarda məqalələr"), cite(pick(works, "A"), style, l));
            text(doc, ReportDoc.t(l, "B. Uluslararası bilimsel toplantılarda sunulan bildiriler", "B. Papers at international meetings",
                    "B. Beynəlxalq elmi toplantılarda məruzələr"), cite(pick(works, "B"), style, l));
            text(doc, ReportDoc.t(l, "C. Yazılan uluslararası kitaplar veya kitaplarda bölümler", "C. International books and chapters",
                    "C. Beynəlxalq kitablar və fəsillər"), cite(pick(works, "C"), style, l));
            text(doc, ReportDoc.t(l, "D. Ulusal hakemli dergilerde yayımlanan makaleler", "D. Articles in national peer-reviewed journals",
                    "D. Milli resenziyalı jurnallarda məqalələr"), cite(pick(works, "D"), style, l));
            text(doc, ReportDoc.t(l, "E. Ulusal bilimsel toplantılarda sunulan bildiriler", "E. Papers at national meetings",
                    "E. Milli elmi toplantılarda məruzələr"), cite(pick(works, "E"), style, l));
            text(doc, ReportDoc.t(l, "F. Diğer yayınlar", "F. Other publications", "F. Digər nəşrlər"), cite(pick(works, "F"), style, l));
            text(doc, ReportDoc.t(l, "5. Projeler", "5. Projects", "5. Layihələr"), projects);
            text(doc, ReportDoc.t(l, "6. İdari Görevler", "6. Administrative positions", "6. İnzibati vəzifələr"), appointments);
            text(doc, ReportDoc.t(l, "7. Patentler", "7. Patents", "7. Patentlər"), ip);
            text(doc, ReportDoc.t(l, "8. Ödüller", "8. Awards", "8. Mükafatlar"), awards);
        } else {
            text(doc, ReportDoc.t(l, "Eğitim", "Education", "Təhsil"), education);
            text(doc, ReportDoc.t(l, "Akademik unvanlar", "Academic titles", "Elmi adlar"), titles);
            text(doc, ReportDoc.t(l, "İdari görevler", "Administrative positions", "İnzibati vəzifələr"), appointments);
            text(doc, ReportDoc.t(l, "Yabancı diller", "Languages", "Dillər"), languages);
            text(doc, ReportDoc.t(l, "Yayınlar", "Publications", "Nəşrlər"), cite(works, style, l));
            text(doc, ReportDoc.t(l, "Projeler", "Projects", "Layihələr"), projects);
            text(doc, ReportDoc.t(l, "Fikri mülkiyet", "Intellectual property", "Əqli mülkiyyət"), ip);
            text(doc, ReportDoc.t(l, "Ödüller ve burslar", "Awards and scholarships", "Mükafatlar və təqaüdlər"), awards);
            text(doc, ReportDoc.t(l, "Tez danışmanlığı", "Thesis supervision", "Dissertasiya rəhbərliyi"), theses);
            text(doc, ReportDoc.t(l, "Bilimsel faaliyetler", "Scholarly activities", "Elmi fəaliyyətlər"), activities);
        }
        return doc;
    }

    private static void text(ReportDoc doc, String title, List<String> entries) {
        doc.sections.add(ReportDoc.Section.text(title, null, entries));
    }

    private static List<Map<String, Object>> pick(List<Map<String, Object>> works, String yokGroup) {
        return works.stream().filter(w -> yokGroup.equals(w.get("yok"))).toList();
    }

    /** Bibliographic details of the drilled works (same set as the pub.count card of the person). */
    static List<Map<String, Object>> works(JdbcTemplate jdbc, List<Map<String, Object>> drill, String locale) {
        List<UUID> ids = drill.stream().map(r -> (UUID) r.get("work_id")).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT p.id, p.year, p.publication_type, p.scope, p.venue_name, p.volume, p.issue, p.pages,
                  coalesce(p.title->>(p.title->>'lang'), p.title->>?, p.title->>'en', p.title->>'tr', p.title->>'az', p.title->>'und') AS title,
                  (SELECT string_agg(c.name, '|' ORDER BY c.position) FROM publication_contributor c WHERE c.publication_id = p.id) AS authors,
                  (SELECT min(i.value) FROM publication_identifier i WHERE i.publication_id = p.id AND i.scheme = 'doi' AND i.deleted_at IS NULL) AS doi,
                  EXISTS (SELECT 1 FROM f_work_index x WHERE x.work_id = p.id AND (x.wos_core OR x.index_code = 'core:scopus')) AS intl_indexed,
                  EXISTS (SELECT 1 FROM f_work_index x WHERE x.work_id = p.id AND x.index_code IN ('wos:cpci_s', 'wos:cpci_ssh')) AS cpci,
                  coalesce((SELECT (r.meta->>'journalArticle')::boolean FROM ref_item r WHERE r.list_code = 'publication_type'
                     AND r.code = p.publication_type AND r.deleted_at IS NULL), false) AS journal
                FROM publication p WHERE p.id = ANY(?::uuid[]) ORDER BY p.year DESC NULLS LAST, 9""", locale, Projector.array(ids));
        for (Map<String, Object> r : rows) {
            r.put("yok", yokGroup(r));
        }
        return rows;
    }

    static String yokGroup(Map<String, Object> r) {
        String type = String.valueOf(r.get("publication_type"));
        boolean international = "core:international".equals(r.get("scope"));
        boolean indexed = Boolean.TRUE.equals(r.get("intl_indexed"));
        if (Boolean.TRUE.equals(r.get("journal"))) {
            return indexed || international ? "A" : "D";
        }
        if (type.equals("core:conference_paper")) {
            return international || Boolean.TRUE.equals(r.get("cpci")) ? "B" : "E";
        }
        if ((type.equals("core:book") || type.equals("core:book_chapter")) && (international || indexed)) {
            return "C";
        }
        return "F";
    }

    static List<String> cite(List<Map<String, Object>> works, Style style, String locale) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> w : works) {
            out.add(style == Style.APA ? apa(w, locale) : chicago(w, locale));
        }
        return out;
    }

    record Name(String family, String given) {
    }

    /** "Family, Given" or "Given Family" (last token is the family name). */
    static Name name(String raw) {
        String s = raw == null ? "" : raw.strip();
        int comma = s.indexOf(',');
        if (comma > 0) {
            return new Name(s.substring(0, comma).strip(), s.substring(comma + 1).strip());
        }
        int sp = s.lastIndexOf(' ');
        return sp < 0 ? new Name(s, "") : new Name(s.substring(sp + 1), s.substring(0, sp));
    }

    static String initials(String given) {
        StringBuilder b = new StringBuilder();
        for (String part : given.split("[\\s.]+")) {
            if (part.isEmpty()) {
                continue;
            }
            String[] hy = part.split("-");
            for (int i = 0; i < hy.length; i++) {
                if (!hy[i].isEmpty()) {
                    b.append(i > 0 ? "-" : (b.isEmpty() ? "" : " ")).append(Character.toUpperCase(hy[i].charAt(0))).append('.');
                }
            }
        }
        return b.toString();
    }

    private static List<Name> authors(Map<String, Object> w) {
        List<Name> out = new ArrayList<>();
        Object a = w.get("authors");
        if (a != null) {
            for (String n : String.valueOf(a).split("\\|")) {
                if (!n.isBlank()) {
                    out.add(name(n));
                }
            }
        }
        return out;
    }

    /** APA 7: Family, I. I., Family, I., &amp; Family, I. (Year). Title. Venue, vol(issue), pages. https://doi.org/… */
    static String apa(Map<String, Object> w, String locale) {
        List<Name> names = authors(w);
        StringBuilder a = new StringBuilder();
        List<String> parts = new ArrayList<>();
        for (Name n : names.size() > 20 ? names.subList(0, 19) : names) {
            String i = initials(n.given());
            parts.add(n.family() + (i.isEmpty() ? "" : ", " + i));
        }
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                a.append(i == parts.size() - 1 && names.size() <= 20 ? ", & " : ", ");
            }
            a.append(parts.get(i));
        }
        if (names.size() > 20) {
            Name last = names.getLast();
            a.append(", … ").append(last.family()).append(", ").append(initials(last.given()));
        }
        StringBuilder b = new StringBuilder(a);
        b.append(" (").append(w.get("year") == null ? ReportDoc.t(locale, "t.y.", "n.d.", "t.y.") : w.get("year")).append("). ");
        b.append(clean(w.get("title"))).append('.');
        if (w.get("venue_name") != null) {
            b.append(' ').append(w.get("venue_name"));
            if (w.get("volume") != null) {
                b.append(", ").append(w.get("volume"));
            }
            if (w.get("issue") != null) {
                b.append('(').append(w.get("issue")).append(')');
            }
            if (w.get("pages") != null) {
                b.append(", ").append(w.get("pages"));
            }
            b.append('.');
        }
        if (w.get("doi") != null) {
            b.append(" https://doi.org/").append(w.get("doi"));
        }
        return b.toString().strip();
    }

    /** Chicago author-date: Family, Given, Given Family, and Given Family. Year. "Title." Venue vol (issue): pages. https://doi.org/… */
    static String chicago(Map<String, Object> w, String locale) {
        List<Name> names = authors(w);
        StringBuilder a = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            Name n = names.get(i);
            String formatted = i == 0 ? n.family() + (n.given().isEmpty() ? "" : ", " + n.given())
                    : (n.given().isEmpty() ? "" : n.given() + " ") + n.family();
            if (i > 0) {
                a.append(i == names.size() - 1 ? (names.size() > 2 ? ", and " : " and ") : ", ");
            }
            a.append(formatted);
        }
        StringBuilder b = new StringBuilder(a);
        b.append(". ").append(w.get("year") == null ? ReportDoc.t(locale, "t.y.", "n.d.", "t.y.") : w.get("year")).append(". ");
        b.append('"').append(clean(w.get("title"))).append(".\"");
        if (w.get("venue_name") != null) {
            b.append(' ').append(w.get("venue_name"));
            if (w.get("volume") != null) {
                b.append(' ').append(w.get("volume"));
            }
            if (w.get("issue") != null) {
                b.append(" (").append(w.get("issue")).append(')');
            }
            if (w.get("pages") != null) {
                b.append(": ").append(w.get("pages"));
            }
            b.append('.');
        }
        if (w.get("doi") != null) {
            b.append(" https://doi.org/").append(w.get("doi")).append('.');
        }
        return b.toString().strip();
    }

    private static String clean(Object title) {
        String t = title == null ? "—" : String.valueOf(title).strip();
        return t.endsWith(".") ? t.substring(0, t.length() - 1) : t;
    }

    /** A drill row of a record metric as one CV line: title (type), dates. */
    static List<String> records(List<Map<String, Object>> rows, String locale) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            StringBuilder b = new StringBuilder(r.get("title") == null ? "—" : String.valueOf(r.get("title")));
            Object start = r.get("start_date") != null ? r.get("start_date") : r.get("event_date") != null ? r.get("event_date")
                    : r.get("application_date");
            Object end = r.get("end_date") != null ? r.get("end_date") : r.get("registration_date");
            if (start != null || end != null) {
                b.append(" (").append(start == null ? "" : start).append(end == null ? "" : " – " + end).append(')');
            }
            if (r.get("participants") != null) {
                b.append(". ").append(r.get("participants"));
            }
            out.add(b.toString());
        }
        return out;
    }

    static Map<String, Object> meta() {
        return new LinkedHashMap<>();
    }
}
