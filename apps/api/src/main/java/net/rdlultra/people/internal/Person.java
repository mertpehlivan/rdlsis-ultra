package net.rdlultra.people.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import net.rdlultra.people.PersonDirectory.PersonSummary;
import net.rdlultra.shared.domain.BaseEntity;
import net.rdlultra.shared.domain.Ids;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.text.Slugs;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

@Entity
@Table(name = "person")
class Person extends BaseEntity {

    enum Status { ACTIVE, LEFT, ERASED }

    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId = Ids.newPublicId();

    @Column(nullable = false)
    private String slug;

    @Column(name = "given_name", nullable = false)
    private String givenName;

    @Column(name = "family_name", nullable = false)
    private String familyName;

    private String patronymic;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "name_variants", nullable = false, columnDefinition = "text[]")
    private String[] nameVariants = new String[0];

    private String email;

    /** S2 (sensitive): only aggregated statistics, never shown per person. */
    private String gender;

    @Column(name = "birth_year")
    private Short birthYear;

    @ColumnTransformer(write = "?::jsonb")
    @Column(columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText biography;

    @ColumnTransformer(write = "?::jsonb")
    @Column(name = "research_interests", columnDefinition = "jsonb")
    @jakarta.persistence.Convert(converter = net.rdlultra.shared.json.LocalizedTextConverter.class)
    private LocalizedText researchInterests;

    @Column(name = "photo_object_key")
    private String photoObjectKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status = Status.ACTIVE;

    /** M7: opt-in; the institution setting decides the value for new people when the creator does not. */
    @Column(name = "public_profile", nullable = false)
    private boolean publicProfile;

    /** M7 section visibility on the public profile. */
    @Column(name = "employment_public", nullable = false)
    private boolean employmentPublic;

    @Column(name = "languages_public", nullable = false)
    private boolean languagesPublic;

    @Column(name = "research_areas_public", nullable = false)
    private boolean researchAreasPublic = true;

    /** Ş4: contact details, public only when {@link #contactPublic}. */
    private String phone;

    private String office;

    private String website;

    @Column(name = "contact_public", nullable = false)
    private boolean contactPublic;

    @Column(name = "maw_external_ref")
    private String mawExternalRef;

    @Column(name = "maw_researcher_id")
    private Long mawResearcherId;

    @Column(name = "last_user_edit_at")
    private Instant lastUserEditAt;

    @Column(name = "search_text")
    private String searchText;

    protected Person() {
    }

    Person(String givenName, String familyName, String slug) {
        this.slug = slug;
        rename(givenName, familyName, null, List.of());
        this.mawExternalRef = "rdl:" + getId();
    }

    void rename(String given, String family, String patronymic, List<String> manualVariants) {
        this.givenName = given.strip();
        this.familyName = family.strip();
        this.patronymic = patronymic == null || patronymic.isBlank() ? null : patronymic.strip();
        java.util.LinkedHashSet<String> v = new java.util.LinkedHashSet<>(manualVariants);
        v.addAll(NameVariants.generate(givenName, familyName));
        this.nameVariants = v.toArray(String[]::new);
        this.searchText = Slugs.fold(givenName + " " + familyName + " " + String.join(" ", v));
    }

    void updateDetails(String email, String gender, Short birthYear, LocalizedText biography,
                       LocalizedText researchInterests, Boolean publicProfile) {
        this.email = email == null || email.isBlank() ? null : email.strip().toLowerCase(java.util.Locale.ROOT);
        this.gender = gender;
        this.birthYear = birthYear;
        this.biography = biography;
        this.researchInterests = researchInterests;
        if (publicProfile != null) {
            this.publicProfile = publicProfile;
        }
    }

    void updateContact(String phone, String office, String website, boolean contactPublic) {
        this.phone = blankToNull(phone);
        this.office = blankToNull(office);
        this.website = blankToNull(website);
        this.contactPublic = contactPublic;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    void setSectionVisibility(Boolean employment, Boolean languages, Boolean researchAreas) {
        if (employment != null) {
            this.employmentPublic = employment;
        }
        if (languages != null) {
            this.languagesPublic = languages;
        }
        if (researchAreas != null) {
            this.researchAreasPublic = researchAreas;
        }
    }

    void setPublicProfile(boolean publicProfile) {
        this.publicProfile = publicProfile;
    }

    boolean isEmploymentPublic() {
        return employmentPublic;
    }

    boolean isLanguagesPublic() {
        return languagesPublic;
    }

    boolean isResearchAreasPublic() {
        return researchAreasPublic;
    }

    void changeSlug(String slug) {
        this.slug = slug;
    }

    void setStatus(Status status) {
        this.status = status;
    }

    void setPhoto(String key) {
        this.photoObjectKey = key;
    }

    void touchedByUser(Instant at) {
        this.lastUserEditAt = at;
    }

    /** Overrides the derived join key (used by the rdl-sis migration to keep MAW records linked). */
    void setMawExternalRef(String ref) {
        this.mawExternalRef = ref;
    }

    void setMawResearcherId(Long id) {
        this.mawResearcherId = id;
    }

    /** KVKK erasure: remove personal data; the row stays as a tombstone for referential integrity. */
    void erase(Instant at) {
        this.givenName = "—";
        this.familyName = "—";
        this.patronymic = null;
        this.nameVariants = new String[0];
        this.email = null;
        this.gender = null;
        this.birthYear = null;
        this.biography = null;
        this.researchInterests = null;
        this.photoObjectKey = null;
        this.publicProfile = false;
        this.employmentPublic = false;
        this.languagesPublic = false;
        this.researchAreasPublic = false;
        this.phone = null;
        this.office = null;
        this.website = null;
        this.contactPublic = false;
        this.searchText = null;
        this.slug = "erased-" + getPublicId();
        this.status = Status.ERASED;
        this.mawExternalRef = null;
        markDeleted(at);
    }

    String displayName() {
        return givenName + " " + familyName;
    }

    PersonSummary toSummary() {
        return new PersonSummary(getId(), publicId, slug, givenName, familyName, displayName(), status.name(),
                publicProfile, mawExternalRef, List.of(nameVariants));
    }

    String getPublicId() {
        return publicId;
    }

    String getSlug() {
        return slug;
    }

    String getGivenName() {
        return givenName;
    }

    String getFamilyName() {
        return familyName;
    }

    String getPatronymic() {
        return patronymic;
    }

    List<String> getNameVariants() {
        return List.of(nameVariants);
    }

    String getEmail() {
        return email;
    }

    String getGender() {
        return gender;
    }

    Short getBirthYear() {
        return birthYear;
    }

    LocalizedText getBiography() {
        return biography;
    }

    LocalizedText getResearchInterests() {
        return researchInterests;
    }

    String getPhotoObjectKey() {
        return photoObjectKey;
    }

    Status getStatus() {
        return status;
    }

    boolean isPublicProfile() {
        return publicProfile;
    }

    String getPhone() {
        return phone;
    }

    String getOffice() {
        return office;
    }

    String getWebsite() {
        return website;
    }

    boolean isContactPublic() {
        return contactPublic;
    }

    String getMawExternalRef() {
        return mawExternalRef;
    }

    Long getMawResearcherId() {
        return mawResearcherId;
    }

    Instant getLastUserEditAt() {
        return lastUserEditAt;
    }
}
