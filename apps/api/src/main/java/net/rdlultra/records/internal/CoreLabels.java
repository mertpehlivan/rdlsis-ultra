package net.rdlultra.records.internal;

import net.rdlultra.records.CoreKind;
import net.rdlultra.records.FieldType;
import net.rdlultra.records.FormSchema.FieldDef;
import net.rdlultra.shared.domain.LocalizedText;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Default academic labels for core fields (glossary-aligned) and the starter draft generated for a
 * new record type. Institutions relabel freely; the binding stays locked.
 */
final class CoreLabels {

    private static final Map<String, LocalizedText> LABELS = Map.ofEntries(
            Map.entry("title", t("Başlık", "Title", "Başlıq")),
            Map.entry("publication_type", t("Eser türü", "Type of work", "Əsərin növü")),
            Map.entry("year", t("Yayın yılı", "Year of publication", "Nəşr ili")),
            Map.entry("publication_date", t("Yayın tarihi", "Publication date", "Nəşr tarixi")),
            Map.entry("contributors", t("Yazarlar", "Authors", "Müəlliflər")),
            Map.entry("venue", t("Yayın organı", "Venue", "Nəşr orqanı")),
            Map.entry("doi", t("DOI", "DOI", "DOI")),
            Map.entry("isbn", t("ISBN", "ISBN", "ISBN")),
            Map.entry("issn", t("ISSN", "ISSN", "ISSN")),
            Map.entry("volume", t("Cilt", "Volume", "Cild")),
            Map.entry("issue", t("Sayı", "Issue", "Say")),
            Map.entry("pages", t("Sayfalar", "Pages", "Səhifələr")),
            Map.entry("language", t("Dil", "Language", "Dil")),
            Map.entry("abstract", t("Öz", "Abstract", "Xülasə")),
            Map.entry("keywords", t("Anahtar kelimeler", "Keywords", "Açar sözlər")),
            Map.entry("scope", t("Kapsam", "Scope", "Əhatə")),
            Map.entry("peer_reviewed", t("Hakemli", "Peer-reviewed", "Rəyçili")),
            Map.entry("open_access", t("Açık erişim durumu", "Open access status", "Açıq giriş statusu")),
            Map.entry("url", t("Bağlantı", "URL", "Keçid")),
            Map.entry("sdgs", t("Sürdürülebilir Kalkınma Amaçları", "Sustainable Development Goals", "Davamlı İnkişaf Məqsədləri")),
            Map.entry("project_type", t("Proje türü", "Project type", "Layihənin növü")),
            Map.entry("period", t("Dönem", "Period", "Dövr")),
            Map.entry("funder", t("Destekleyen kuruluş", "Funder", "Maliyyələşdirən təşkilat")),
            Map.entry("funder_ror", t("Destekleyen kuruluş (ROR)", "Funder (ROR)", "Maliyyələşdirən təşkilat (ROR)")),
            Map.entry("programme", t("Destek programı", "Funding programme", "Maliyyələşdirmə proqramı")),
            Map.entry("grant_number", t("Proje / hibe numarası", "Grant number", "Qrant nömrəsi")),
            Map.entry("budget", t("Bütçe", "Budget", "Büdcə")),
            Map.entry("role", t("Görev", "Role", "Rol")),
            Map.entry("status", t("Durum", "Status", "Status")),
            Map.entry("participants", t("Katılımcılar", "Participants", "İştirakçılar")),
            Map.entry("ip_type", t("Fikri hak türü", "Type of intellectual property", "Əqli mülkiyyətin növü")),
            Map.entry("office", t("Tescil ofisi", "Registration office", "Qeydiyyat ofisi")),
            Map.entry("application_number", t("Başvuru numarası", "Application number", "Müraciət nömrəsi")),
            Map.entry("application_date", t("Başvuru tarihi", "Application date", "Müraciət tarixi")),
            Map.entry("registration_number", t("Tescil numarası", "Registration number", "Qeydiyyat nömrəsi")),
            Map.entry("registration_date", t("Tescil tarihi", "Registration date", "Qeydiyyat tarixi")),
            Map.entry("inventors", t("Buluş sahipleri", "Inventors", "İxtiraçılar")),
            Map.entry("student_name", t("Öğrencinin adı soyadı", "Student name", "Tələbənin adı və soyadı")),
            Map.entry("thesis_title", t("Tez başlığı", "Thesis title", "Dissertasiyanın adı")),
            Map.entry("degree_level", t("Öğrenim düzeyi", "Degree level", "Təhsil səviyyəsi")),
            Map.entry("advisor_role", t("Danışmanlık türü", "Supervision role", "Rəhbərliyin növü")),
            Map.entry("institution", t("Kurum", "Institution", "Təşkilat")),
            Map.entry("internal_student", t("Kurum içi öğrenci", "Internal student", "Daxili tələbə")),
            Map.entry("course_name", t("Ders adı", "Course title", "Fənnin adı")),
            Map.entry("course_code", t("Ders kodu", "Course code", "Fənnin kodu")),
            Map.entry("academic_year", t("Akademik yıl", "Academic year", "Tədris ili")),
            Map.entry("semester", t("Dönem", "Semester", "Semestr")),
            Map.entry("level", t("Öğretim düzeyi", "Level of study", "Təhsil pilləsi")),
            Map.entry("weekly_theory_hours", t("Haftalık teorik saat", "Weekly lecture hours", "Həftəlik nəzəri saat")),
            Map.entry("weekly_practice_hours", t("Haftalık uygulama saati", "Weekly practical hours", "Həftəlik praktik saat")),
            Map.entry("student_count", t("Öğrenci sayısı", "Number of students", "Tələbə sayı")),
            Map.entry("award_type", t("Ödül türü", "Type of award", "Mükafatın növü")),
            Map.entry("grantor", t("Veren kuruluş", "Awarding body", "Təqdim edən təşkilat")),
            Map.entry("date", t("Tarih", "Date", "Tarix")),
            Map.entry("amount", t("Tutar", "Amount", "Məbləğ")),
            Map.entry("recipients", t("Ödül sahipleri", "Recipients", "Mükafat sahibləri")),
            Map.entry("country", t("Ülke", "Country", "Ölkə")));

    /** Core fields that are required by default (identity of the record). */
    private static final Set<String> REQUIRED = Set.of("title", "publication_type", "year", "contributors",
            "project_type", "period", "ip_type", "student_name", "degree_level", "course_name", "academic_year",
            "semester", "award_type");

    /** Default reference list for REF core fields. */
    private static final Map<String, String> LISTS = Map.ofEntries(
            Map.entry("publication_type", "publication_type"), Map.entry("language", "language"),
            Map.entry("scope", "scope"), Map.entry("open_access", "open_access_status"),
            Map.entry("project_type", "project_type"), Map.entry("programme", "funding_programme"),
            Map.entry("role", "role"), Map.entry("status", "record_status"), Map.entry("ip_type", "ip_type"),
            Map.entry("office", "ip_office"), Map.entry("degree_level", "degree_level"),
            Map.entry("advisor_role", "supervision_role"), Map.entry("semester", "semester"),
            Map.entry("level", "degree_level"), Map.entry("award_type", "award_type"), Map.entry("country", "country"));

    private CoreLabels() {
    }

    static LocalizedText label(String core) {
        return LABELS.getOrDefault(core, t(core, core, core));
    }

    static String defaultList(String core) {
        return LISTS.get(core);
    }

    static List<FieldDef> starterFields(CoreKind kind) {
        List<FieldDef> out = new ArrayList<>();
        for (Map.Entry<String, FieldType> e : kind.coreFields().entrySet()) {
            String key = e.getKey();
            FieldType type = e.getValue();
            boolean multiple = type == FieldType.REF && "sdgs".equals(key);
            out.add(new FieldDef(key, type, label(key), null, REQUIRED.contains(key), null, null, key,
                    type == FieldType.REF ? defaultList(key) : null, multiple, type == FieldType.DATE ? "day" : null,
                    type == FieldType.DATE_RANGE, null, null, type == FieldType.TEXT ? 1000 : null, null, false, null));
        }
        out.sort(java.util.Comparator.comparing(f -> REQUIRED.contains(f.key()) ? 0 : 1));
        return out;
    }

    private static LocalizedText t(String tr, String en, String az) {
        return LocalizedText.of(tr, en, az);
    }
}
