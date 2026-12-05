package net.rdlultra.platform.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import net.rdlultra.platform.InstitutionInfo.Institution;
import net.rdlultra.platform.SettingsData;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.LocalizedText;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/** Single row: the institution this installation serves (K2: one installation per institution). */
@Entity
@Table(name = "institution_settings")
class InstitutionSettings extends BaseEntity {

    @ColumnTransformer(write = "?::jsonb")
    @Column(nullable = false, columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText name;

    @Column(name = "short_name")
    private String shortName;

    @Column(name = "ror_id")
    private String rorId;

    @Column(name = "country_code", nullable = false)
    private String countryCode;

    @Column(name = "region_profile", nullable = false)
    private String regionProfile;

    @Column(name = "default_locale", nullable = false)
    private String defaultLocale;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "required_locales", nullable = false, columnDefinition = "text[]")
    private String[] requiredLocales;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "fallback_chain", nullable = false, columnDefinition = "text[]")
    private String[] fallbackChain;

    @Column(name = "primary_color")
    private String primaryColor;

    @Column(name = "logo_object_key")
    private String logoObjectKey;

    @Column(name = "public_base_url")
    private String publicBaseUrl;

    @Column(name = "contact_email")
    private String contactEmail;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "name_variants", nullable = false, columnDefinition = "text[]")
    private String[] nameVariants = new String[0];

    @Column(name = "setup_completed_at")
    private Instant setupCompletedAt;

    /** M7: whether newly created people get a public profile (false = explicit opt-in per person). */
    @Column(name = "public_profile_default", nullable = false)
    private boolean publicProfileDefault;

    protected InstitutionSettings() {
    }

    InstitutionSettings(SettingsData d) {
        apply(d);
    }

    void apply(SettingsData d) {
        this.name = d.name();
        this.shortName = d.shortName();
        this.rorId = d.rorId();
        this.countryCode = d.countryCode();
        this.regionProfile = d.regionProfile();
        this.defaultLocale = d.defaultLocale();
        this.requiredLocales = d.requiredLocales().toArray(String[]::new);
        this.fallbackChain = d.fallbackChain().toArray(String[]::new);
        this.primaryColor = d.primaryColor();
        this.publicBaseUrl = d.publicBaseUrl();
        this.contactEmail = d.contactEmail();
        this.nameVariants = d.nameVariants() == null ? new String[0] : d.nameVariants().toArray(String[]::new);
        if (d.publicProfileDefault() != null) {
            this.publicProfileDefault = d.publicProfileDefault();
        }
    }

    void setPublicBaseUrl(String url) {
        this.publicBaseUrl = url;
    }

    void setLogoObjectKey(String key) {
        this.logoObjectKey = key;
    }

    /** SHA-256 of the active logo (institution_logo), or null. */
    String getLogoObjectKey() {
        return logoObjectKey;
    }

    void markSetupCompleted(Instant at) {
        this.setupCompletedAt = at;
    }

    Institution toView() {
        return new Institution(name, shortName, rorId, countryCode, regionProfile, defaultLocale,
                List.of(requiredLocales), List.of(fallbackChain), primaryColor,
                // the version parameter changes with the content, so the logo can be cached as immutable
                logoObjectKey == null ? null : "/api/v1/public/institution/logo?v=" + logoObjectKey.substring(0, 12),
                publicBaseUrl, contactEmail,
                List.of(nameVariants), publicProfileDefault);
    }

    SettingsData toData() {
        return new SettingsData(name, shortName, rorId, countryCode, regionProfile, defaultLocale,
                List.of(requiredLocales), List.of(fallbackChain), primaryColor, publicBaseUrl, contactEmail,
                List.of(nameVariants), publicProfileDefault);
    }
}
