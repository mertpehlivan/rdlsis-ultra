package net.rdlultra.access;

/** Codes of the roles seeded at installation (docs/spec/istatistik-roller-panolar.md §2). */
public final class SystemRoles {

    public static final String SYSTEM_ADMIN = "SISTEM_YONETICISI";
    public static final String RECTOR = "REKTOR";
    public static final String VICE_RECTOR = "REKTOR_YRD";
    public static final String UNIT_HEAD = "BIRIM_YONETICISI";
    public static final String UNIT_HEAD_DEPUTY = "BIRIM_YONETICI_YRD";
    public static final String DEPARTMENT_HEAD = "BOLUM_BASKANI";
    public static final String DIVISION_HEAD = "ABD_BASKANI";
    public static final String CENTER_DIRECTOR = "MERKEZ_MUDURU";
    public static final String QUALITY_COORDINATOR = "KALITE_KOORD";
    public static final String RESEARCH_COORDINATOR = "ARASTIRMA_KOORD";
    public static final String TECH_TRANSFER = "TTO";
    public static final String INTERNATIONAL_OFFICE = "ULUSLARARASI_OFIS";
    public static final String LIBRARY = "KUTUPHANE";
    public static final String DATA_STEWARD = "VERI_SORUMLUSU";
    public static final String RESEARCHER = "ARASTIRMACI";

    private SystemRoles() {
    }
}
