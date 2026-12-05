package net.rdlultra.people.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.organization.OrgDirectory;
import net.rdlultra.organization.UnitEvents;
import net.rdlultra.people.PeopleEvents;
import net.rdlultra.people.PersonDirectory;
import net.rdlultra.reference.ReferenceData;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.LocalizedText;
import net.rdlultra.shared.text.Slugs;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@Transactional(readOnly = true)
class PeopleService implements PersonDirectory, net.rdlultra.people.PeopleIntegration {

    private final PersonRepository people;
    private final AffiliationRepository affiliations;
    private final AcademicTitleRepository titles;
    private final DegreeRepository degrees;
    private final AppointmentRepository appointments;
    private final PersonIdentifierRepository identifiers;
    private final EmploymentRepository employment;
    private final LanguageSkillRepository languages;
    private final ResearchAreaRepository researchAreas;
    private final net.rdlultra.platform.InstitutionInfo institution;
    private final ReferenceData reference;
    private final OrgDirectory org;
    private final UserDirectory users;
    private final AccessService access;
    private final AuditLog audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final FileErasureLedger erasureLedger;

    PeopleService(PersonRepository people, AffiliationRepository affiliations, AcademicTitleRepository titles,
                  DegreeRepository degrees, AppointmentRepository appointments, PersonIdentifierRepository identifiers,
                  EmploymentRepository employment, LanguageSkillRepository languages, ResearchAreaRepository researchAreas,
                  net.rdlultra.platform.InstitutionInfo institution, ReferenceData reference, OrgDirectory org,
                  UserDirectory users, AccessService access, AuditLog audit, ApplicationEventPublisher events, Clock clock,
                  FileErasureLedger erasureLedger) {
        this.erasureLedger = erasureLedger;
        this.researchAreas = researchAreas;
        this.institution = institution;
        this.people = people;
        this.affiliations = affiliations;
        this.titles = titles;
        this.degrees = degrees;
        this.appointments = appointments;
        this.identifiers = identifiers;
        this.employment = employment;
        this.languages = languages;
        this.reference = reference;
        this.org = org;
        this.users = users;
        this.access = access;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    record PersonData(String givenName, String familyName, String patronymic, List<String> manualVariants,
                      String email, String gender, Short birthYear, LocalizedText biography,
                      LocalizedText researchInterests, Boolean publicProfile, Contact contact) {
    }

    /** Ş4 contact details; {@code contactPublic} controls the public profile. */
    record Contact(String phone, String office, String website, boolean contactPublic) {
    }

    // ---------------------------------------------------------------- PersonDirectory

    @Override
    public Optional<PersonSummary> find(UUID personId) {
        return people.findById(personId).map(Person::toSummary);
    }

    @Override
    public Optional<UUID> primaryUnitOn(UUID personId, LocalDate day) {
        return affiliations.findByPerson(personId).stream()
                .filter(a -> a.activeOn(day))
                .sorted(Comparator.comparing((Affiliation a) -> !a.primary).thenComparing(a -> a.startDate))
                .map(a -> a.unitId)
                .findFirst();
    }

    @Override
    public List<AffiliationView> affiliations(UUID personId) {
        return affiliations.findByPerson(personId).stream()
                .map(a -> new AffiliationView(a.getId(), a.unitId, a.staffPosition, a.primary, a.ftePercent,
                        a.startDate, a.endDate))
                .toList();
    }

    Person load(UUID id) {
        return people.findById(id).filter(p -> !p.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("Person", id));
    }

    Page<Person> search(String q, List<UUID> unitScope, String status, Pageable pageable) {
        String folded = q == null || q.isBlank() ? null : Slugs.fold(q.strip());
        boolean anyUnit = unitScope != null;
        List<UUID> units = anyUnit && !unitScope.isEmpty() ? unitScope : List.of(new UUID(0, 0));
        return people.search(folded, anyUnit, units, status, pageable);
    }

    @Override
    public Map<String, String> identifiers(UUID personId) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        identifiers.findByPerson(personId).forEach(i -> out.putIfAbsent(i.scheme, i.value));
        return out;
    }

    @Override
    @Transactional
    public void linkMawResearcher(UUID personId, long mawResearcherId) {
        Person p = load(personId);
        if (p.getMawResearcherId() == null || p.getMawResearcherId() != mawResearcherId) {
            p.setMawResearcherId(mawResearcherId);
            audit.record(AuditEntry.of("person.maw_link", "Person", personId).withSubject(personId)
                    .withChanges(Map.of("mawResearcherId", mawResearcherId)));
        }
    }

    // ---------------------------------------------------------------- person

    @Transactional
    Person create(PersonData d, UUID unitId, String staffPosition, LocalDate startDate) {
        Person p = new Person(d.givenName(), d.familyName(), uniqueSlug(d.givenName(), d.familyName(), null));
        // M7: without an explicit choice the institution default applies (installation default: not public)
        p.setPublicProfile(institution.current().map(net.rdlultra.platform.InstitutionInfo.Institution::publicProfileDefault)
                .orElse(false));
        apply(p, d);
        people.save(p);
        audit.record(AuditEntry.of("person.create", "Person", p.getId()).withSubject(p.getId())
                .withChanges(Map.of("name", p.displayName())));
        if (unitId != null) {
            addAffiliation(p.getId(), unitId, staffPosition, true, (short) 100, startDate, null, false, null, null);
        }
        events.publishEvent(new PeopleEvents.PersonChanged(p.getId()));
        return p;
    }

    @Transactional
    Person update(UUID id, long version, PersonData d) {
        Person p = load(id);
        if (p.getVersion() != version) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
        String before = p.displayName();
        apply(p, d);
        String slug = uniqueSlug(d.givenName(), d.familyName(), id);
        if (!slug.equals(p.getSlug())) {
            String oldSlug = p.getSlug();
            p.changeSlug(slug);
            events.publishEvent(new PeopleEvents.PersonSlugChanged(id, oldSlug, slug));
        }
        audit.record(AuditEntry.of("person.update", "Person", id).withSubject(id)
                .withChanges(Map.of("name", List.of(before, p.displayName()))));
        events.publishEvent(new PeopleEvents.PersonChanged(id));
        return p;
    }

    private void apply(Person p, PersonData d) {
        p.rename(d.givenName(), d.familyName(), d.patronymic(), d.manualVariants() == null ? List.of() : d.manualVariants());
        p.updateDetails(d.email(), d.gender(), d.birthYear(), d.biography(), d.researchInterests(), d.publicProfile());
        Contact c = d.contact() == null ? new Contact(null, null, null, false) : d.contact();
        p.updateContact(c.phone(), c.office(), c.website(), c.contactPublic());
    }

    /** M7: public profile and section-level visibility (owner self-service or manager); null keeps the value. */
    @Transactional
    Person updateVisibility(UUID id, Boolean publicProfile, Boolean employment, Boolean languages, Boolean areas,
                            boolean byOwner) {
        Person p = load(id);
        if (publicProfile != null) {
            p.setPublicProfile(publicProfile);
        }
        p.setSectionVisibility(employment, languages, areas);
        if (byOwner) {
            p.touchedByUser(Instant.now(clock));
        }
        Map<String, Object> changes = new java.util.LinkedHashMap<>();
        changes.put("publicProfile", p.isPublicProfile());
        changes.put("employmentPublic", p.isEmploymentPublic());
        changes.put("languagesPublic", p.isLanguagesPublic());
        changes.put("researchAreasPublic", p.isResearchAreasPublic());
        audit.record(AuditEntry.of("person.visibility", "Person", id).withSubject(id).withChanges(changes));
        events.publishEvent(new PeopleEvents.PersonChanged(id));
        return p;
    }

    /** Contact details only (owner self-service or manager). */
    @Transactional
    Person updateContact(UUID id, Contact c, boolean byOwner) {
        Person p = load(id);
        p.updateContact(c.phone(), c.office(), c.website(), c.contactPublic());
        if (byOwner) {
            p.touchedByUser(Instant.now(clock));
        }
        audit.record(AuditEntry.of("person.contact", "Person", id).withSubject(id)
                .withChanges(Map.of("contactPublic", c.contactPublic())));
        events.publishEvent(new PeopleEvents.PersonChanged(id));
        return p;
    }

    @Transactional
    void setStatus(UUID id, Person.Status status, String reason) {
        Person p = load(id);
        p.setStatus(status);
        audit.record(AuditEntry.of("person.status", "Person", id).withSubject(id)
                .withChanges(Map.of("status", status.name())).withReason(reason));
        events.publishEvent(new PeopleEvents.PersonChanged(id));
    }

    /**
     * KVKK/GDPR erasure: anonymise, shred audit payloads, remove identifiers; MAW deletion follows via event.
     * The erasure ledger outside the database gets an {@code intent} first (no ledger, no erasure: the proof comes
     * first), then {@code committed} after commit or {@code aborted} after rollback; a database restore from an older
     * backup re-applies the erasure ({@link ErasureLedgerJobs}).
     */
    @Transactional
    void erase(UUID id, String reason) {
        Person p = load(id);
        erasureLedger.append(FileErasureLedger.Op.INTENT, id);
        erasureLedger.beginInFlight(id);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        erasureLedger.appendQuietly(FileErasureLedger.Op.COMMITTED, id);
                    }

                    @Override
                    public void afterCompletion(int status) {
                        try {
                            if (status == STATUS_ROLLED_BACK) {
                                erasureLedger.appendQuietly(FileErasureLedger.Op.ABORTED, id);
                            }
                        } finally {
                            erasureLedger.endInFlight(id);
                        }
                    }
                });
        // M6: the free-text reason may name the person — only its hash stays in the (unshreddable) erasure record
        eraseNow(p, Map.of("reasonSha256", net.rdlultra.shared.crypto.Hashing.sha256Hex(reason)), "KVKK erasure");
    }

    /**
     * Re-applies a ledger-recorded erasure after a database restore brought the person back. Writes no ledger entry
     * (the original {@code committed} entry stays the proof). False when the person is gone or already erased.
     */
    @Transactional
    boolean reapplyErasure(UUID id) {
        Optional<Person> p = people.findById(id);
        if (p.isEmpty() || p.get().getStatus() == Person.Status.ERASED) {
            return false;
        }
        eraseNow(p.get(), Map.of("reapplied", true, "source", "erasure-ledger"), "KVKK erasure re-applied after restore");
        return true;
    }

    /** Erasure state as stored (soft-deleted rows included); empty when the person does not exist. */
    Optional<Person.Status> storedStatus(UUID id) {
        return people.findById(id).map(Person::getStatus);
    }

    /** Of the given ids, those whose person row exists and is not erased. */
    List<UUID> notErased(java.util.Collection<UUID> ids) {
        List<UUID> all = List.copyOf(ids);
        List<UUID> out = new java.util.ArrayList<>();
        for (int i = 0; i < all.size(); i += 500) {
            people.findAllById(all.subList(i, Math.min(all.size(), i + 500))).stream()
                    .filter(p -> p.getStatus() != Person.Status.ERASED)
                    .forEach(p -> out.add(p.getId()));
        }
        return out;
    }

    private void eraseNow(Person p, Map<String, Object> auditChanges, String auditReason) {
        UUID id = p.getId();
        Long maw = p.getMawResearcherId();
        String profilePathHash = net.rdlultra.shared.crypto.Hashing.sha256Hex("/researchers/" + p.getSlug());
        identifiers.findByPerson(id).forEach(i -> i.markDeleted(Instant.now(clock)));
        degrees.findByPerson(id).forEach(x -> x.markDeleted(Instant.now(clock)));
        employment.findByPerson(id).forEach(x -> x.markDeleted(Instant.now(clock)));
        languages.findByPerson(id).forEach(x -> x.markDeleted(Instant.now(clock)));
        researchAreas.findByPerson(id).forEach(x -> x.markDeleted(Instant.now(clock)));
        p.erase(Instant.now(clock));
        // M6: the linked account is disabled + anonymised and its sessions end (identity is upstream of people)
        users.eraseForPerson(id);
        audit.record(AuditEntry.of("person.erase", "Person", id).withChanges(auditChanges).withReason(auditReason));
        audit.erasePerson(id);
        events.publishEvent(new PeopleEvents.PersonErased(id, maw, profilePathHash));
    }

    // ---------------------------------------------------------------- affiliations

    @Transactional
    Affiliation addAffiliation(UUID personId, UUID unitId, String staffPosition, boolean primary, short fte,
                               LocalDate start, LocalDate end, boolean startEstimated, String employmentType,
                               String specialty) {
        load(personId);
        if (employmentType != null) {
            reference.requireActive("employment_type", employmentType);
        }
        org.find(unitId).orElseThrow(() -> new DomainException.NotFound("OrgUnit", unitId));
        reference.requireActive("staff_position", staffPosition);
        if (start == null) {
            throw new DomainException.Invalid("start_date_required", "startDate");
        }
        if (primary) {
            // at most one primary membership at any time: close overlapping primaries the day before
            affiliations.findByPerson(personId).stream()
                    .filter(a -> a.primary && a.activeOn(start))
                    .forEach(a -> a.endDate = start.minusDays(1));
        }
        Affiliation na = new Affiliation(personId, unitId, staffPosition, primary, fte, start, end);
        na.startDateEstimated = startEstimated;
        na.employmentType = employmentType;
        na.specialty = blank(specialty);
        Affiliation a = affiliations.save(na);
        audit.record(AuditEntry.of("affiliation.add", "Affiliation", a.getId()).withSubject(personId)
                .withChanges(Map.of("unit", unitId.toString(), "position", staffPosition, "start", start.toString(),
                        "startEstimated", startEstimated)));
        events.publishEvent(new PeopleEvents.AffiliationChanged(personId));
        return a;
    }

    /** M3: the affiliation must belong to the person named in the path (authorisation is per person). */
    @Transactional
    void endAffiliation(UUID personId, UUID affiliationId, LocalDate lastDay) {
        Affiliation a = affiliations.findById(affiliationId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("Affiliation", affiliationId));
        if (lastDay.isBefore(a.startDate)) {
            throw new DomainException.Invalid("invalid_date_range", "end before start");
        }
        a.endDate = lastDay;
        audit.record(AuditEntry.of("affiliation.end", "Affiliation", affiliationId).withSubject(a.personId)
                .withChanges(Map.of("end", lastDay.toString())));
        events.publishEvent(new PeopleEvents.AffiliationChanged(a.personId));
    }

    /** Unit merge (organization event): memberships move to the target from the effective date. */
    @ApplicationModuleListener
    void on(UnitEvents.UnitsMerged e) {
        for (Affiliation a : affiliations.findByUnit(e.sourceId())) {
            if (a.activeOn(e.effectiveDate()) || (a.endDate == null)) {
                a.endDate = e.effectiveDate().minusDays(1);
                affiliations.save(new Affiliation(a.personId, e.targetId(), a.staffPosition, a.primary, a.ftePercent,
                        e.effectiveDate(), null));
                audit.record(AuditEntry.of("affiliation.transfer", "Affiliation", a.getId()).withSubject(a.personId)
                        .withChanges(Map.of("from", e.sourceId().toString(), "to", e.targetId().toString())));
                events.publishEvent(new PeopleEvents.AffiliationChanged(a.personId));
            }
        }
    }

    // ---------------------------------------------------------------- titles & degrees

    @Transactional
    AcademicTitleAward addTitle(UUID personId, String titleCode, LocalDate conferredOn, String field) {
        load(personId);
        reference.requireActive("academic_title", titleCode);
        AcademicTitleAward t = titles.save(new AcademicTitleAward(personId, titleCode, conferredOn, field));
        audit.record(AuditEntry.of("title.add", "AcademicTitleAward", t.getId()).withSubject(personId)
                .withChanges(Map.of("title", titleCode, "date", String.valueOf(conferredOn))));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
        return t;
    }

    /** Optional degree details from the rdl-sis education form (catalogue coverage "peopleGap"). */
    record DegreeExtra(String facultyName, String departmentName, Short startYear, String thesisStatus,
                       String supervisorName) {
        static final DegreeExtra NONE = new DegreeExtra(null, null, null, null, null);
    }

    @Transactional
    Degree saveDegree(UUID personId, UUID degreeId, String level, String field, String institutionName,
                      String institutionRor, String countryCode, Short year, String thesisTitle) {
        return saveDegree(personId, degreeId, level, field, institutionName, institutionRor, countryCode, year,
                thesisTitle, DegreeExtra.NONE);
    }

    @Transactional
    Degree saveDegree(UUID personId, UUID degreeId, String level, String field, String institutionName,
                      String institutionRor, String countryCode, Short year, String thesisTitle, DegreeExtra extra) {
        load(personId);
        reference.requireActive("degree_level", level);
        if (extra.thesisStatus() != null) {
            reference.requireActive("thesis_status", extra.thesisStatus());
        }
        if (extra.startYear() != null && year != null && year < extra.startYear()) {
            throw new DomainException.Invalid("invalid_date_range", "year before startYear");
        }
        Degree d = degreeId == null ? new Degree(personId)
                : degrees.findById(degreeId).filter(x -> x.personId.equals(personId))
                .orElseThrow(() -> new DomainException.NotFound("Degree", degreeId));
        d.levelCode = level;
        d.field = field;
        d.institutionName = institutionName;
        d.institutionRor = institutionRor;
        d.countryCode = countryCode;
        d.year = year;
        d.thesisTitle = thesisTitle;
        d.facultyName = blank(extra.facultyName());
        d.departmentName = blank(extra.departmentName());
        d.startYear = extra.startYear();
        d.thesisStatus = extra.thesisStatus();
        d.supervisorName = blank(extra.supervisorName());
        degrees.save(d);
        audit.record(AuditEntry.of(degreeId == null ? "degree.add" : "degree.update", "Degree", d.getId())
                .withSubject(personId).withChanges(Map.of("level", level, "institution", String.valueOf(institutionName))));
        return d;
    }

    // ---------------------------------------------------------------- CV: employment & languages (Ş3, Ş5)

    record EmploymentData(String employerName, String employerRor, String countryCode, String positionTitle,
                          String sectorCode, Short startYear, Short startMonth, Short endYear, Short endMonth,
                          String department, String dutyCategory, String institutionType, String description,
                          Boolean universityStaff) {
    }

    record LanguageData(String languageCode, boolean nativeSpeaker, String reading, String writing, String speaking,
                        String listening, String examCode, String examScore, LocalDate examDate, String examPeriod) {
    }

    record ResearchAreaData(LocalizedText area, LocalizedText subArea, List<String> keywords, String classificationCode,
                            Integer sortOrder) {
    }

    private static final java.util.Set<String> CEFR = java.util.Set.of("A1", "A2", "B1", "B2", "C1", "C2");

    @Transactional
    EmploymentHistory saveEmployment(UUID personId, UUID entryId, Long version, EmploymentData d, boolean byOwner) {
        load(personId);
        String country = d.countryCode() == null ? null : d.countryCode().toUpperCase(java.util.Locale.ROOT);
        if (d.sectorCode() != null) {
            reference.requireActive("employment_sector", d.sectorCode());
        }
        if (country != null) {
            reference.requireActive("country", country);
        }
        if (d.dutyCategory() != null) {
            reference.requireActive("duty_category", d.dutyCategory());
        }
        if (d.institutionType() != null) {
            reference.requireActive("institution_type", d.institutionType());
        }
        if ((d.startMonth() != null && d.startYear() == null) || (d.endMonth() != null && d.endYear() == null)) {
            throw new DomainException.Invalid("month_without_year", "month requires year");
        }
        if (d.startYear() != null && d.endYear() != null) {
            int start = d.startYear() * 100 + (d.startMonth() == null ? 1 : d.startMonth());
            int end = d.endYear() * 100 + (d.endMonth() == null ? 12 : d.endMonth());
            if (end < start) {
                throw new DomainException.Invalid("invalid_date_range", "end before start");
            }
        }
        EmploymentHistory e = entryId == null ? new EmploymentHistory(personId)
                : employment.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("EmploymentHistory", entryId));
        stale(entryId, version, e.getVersion());
        e.employerName = d.employerName().strip();
        e.employerRor = blank(d.employerRor());
        e.countryCode = country;
        e.positionTitle = blank(d.positionTitle());
        e.sectorCode = d.sectorCode();
        e.startYear = d.startYear();
        e.startMonth = d.startMonth();
        e.endYear = d.endYear();
        e.endMonth = d.endMonth();
        e.department = blank(d.department());
        e.dutyCategory = d.dutyCategory();
        e.institutionType = d.institutionType();
        e.description = blank(d.description());
        e.universityStaff = d.universityStaff();
        employment.save(e);
        cvTouched(personId, byOwner);
        audit.record(AuditEntry.of(entryId == null ? "employment.add" : "employment.update", "EmploymentHistory", e.getId())
                .withSubject(personId).withChanges(Map.of("employer", e.employerName,
                        "start", String.valueOf(e.startYear), "end", String.valueOf(e.endYear))));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
        return e;
    }

    @Transactional
    LanguageSkill saveLanguage(UUID personId, UUID entryId, Long version, LanguageData d, boolean byOwner) {
        load(personId);
        reference.requireActive("language", d.languageCode());
        if (d.examCode() != null) {
            reference.requireActive("language_exam", d.examCode());
        }
        for (String level : java.util.Arrays.asList(d.reading(), d.writing(), d.speaking(), d.listening())) {
            if (level != null && !CEFR.contains(level)) {
                throw new DomainException.Invalid("invalid_cefr_level", level);
            }
        }
        if (d.examCode() == null && (d.examScore() != null || d.examDate() != null)) {
            throw new DomainException.Invalid("exam_required", "examScore/examDate need examCode");
        }
        LanguageSkill l = entryId == null ? new LanguageSkill(personId)
                : languages.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("LanguageSkill", entryId));
        stale(entryId, version, l.getVersion());
        l.languageCode = d.languageCode();
        l.nativeSpeaker = d.nativeSpeaker();
        l.reading = d.reading();
        l.writing = d.writing();
        l.speaking = d.speaking();
        l.listening = d.listening();
        l.examCode = d.examCode();
        l.examScore = blank(d.examScore());
        l.examDate = d.examDate();
        l.examPeriod = blank(d.examPeriod());
        languages.save(l);
        cvTouched(personId, byOwner);
        audit.record(AuditEntry.of(entryId == null ? "language_skill.add" : "language_skill.update", "LanguageSkill", l.getId())
                .withSubject(personId).withChanges(Map.of("language", l.languageCode, "exam", String.valueOf(l.examCode))));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
        return l;
    }

    // ---------------------------------------------------------------- T4 research areas

    List<ResearchArea> researchAreasOf(UUID personId) {
        return researchAreas.findByPerson(personId);
    }

    @Transactional
    ResearchArea saveResearchArea(UUID personId, UUID entryId, Long version, ResearchAreaData d, boolean byOwner) {
        load(personId);
        if (d.area() == null || d.area().isEmpty()) {
            throw new DomainException.Invalid("area_required", "area");
        }
        if (d.classificationCode() != null) {
            reference.requireActive("research_field", d.classificationCode());
        }
        ResearchArea r = entryId == null ? new ResearchArea(personId)
                : researchAreas.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("ResearchArea", entryId));
        stale(entryId, version, r.getVersion());
        r.area = d.area();
        r.subArea = d.subArea() == null || d.subArea().isEmpty() ? null : d.subArea();
        java.util.LinkedHashSet<String> kw = new java.util.LinkedHashSet<>();
        if (d.keywords() != null) {
            d.keywords().stream().filter(k -> k != null && !k.isBlank()).map(String::strip).limit(50).forEach(kw::add);
        }
        r.keywords = kw.toArray(String[]::new);
        r.classificationCode = d.classificationCode();
        r.sortOrder = d.sortOrder() == null ? 0 : d.sortOrder();
        researchAreas.save(r);
        cvTouched(personId, byOwner);
        audit.record(AuditEntry.of(entryId == null ? "research_area.add" : "research_area.update", "ResearchArea", r.getId())
                .withSubject(personId).withChanges(Map.of("classification", String.valueOf(r.classificationCode))));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
        return r;
    }

    @Transactional
    void removeResearchArea(UUID personId, UUID entryId, boolean byOwner) {
        ResearchArea r = researchAreas.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("ResearchArea", entryId));
        removePart(r, personId, "research_area.remove");
        cvTouched(personId, byOwner);
    }

    List<EmploymentHistory> employmentOf(UUID personId) {
        return employment.findByPerson(personId);
    }

    List<LanguageSkill> languagesOf(UUID personId) {
        return languages.findByPerson(personId);
    }

    @Transactional
    void removeEmployment(UUID personId, UUID entryId, boolean byOwner) {
        EmploymentHistory e = employment.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("EmploymentHistory", entryId));
        removePart(e, personId, "employment.remove");
        cvTouched(personId, byOwner);
    }

    @Transactional
    void removeLanguage(UUID personId, UUID entryId, boolean byOwner) {
        LanguageSkill l = languages.findById(entryId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("LanguageSkill", entryId));
        removePart(l, personId, "language_skill.remove");
        cvTouched(personId, byOwner);
    }

    private void cvTouched(UUID personId, boolean byOwner) {
        if (byOwner) {
            load(personId).touchedByUser(Instant.now(clock));
        }
    }

    private static void stale(UUID entryId, Long expected, long actual) {
        if (entryId != null && expected != null && expected != actual) {
            throw new DomainException.Conflict("stale_version", "The record was changed by someone else");
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    @Transactional
    <T extends net.rdlultra.shared.domain.BaseEntity> void removePart(T part, UUID personId, String action) {
        part.markDeleted(Instant.now(clock));
        audit.record(AuditEntry.of(action, part.getClass().getSimpleName(), part.getId()).withSubject(personId));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
    }

    // ---------------------------------------------------------------- appointments → derived roles (K20)

    @Transactional
    AdminAppointment addAppointment(UUID personId, String positionCode, UUID unitId, LocalDate start, LocalDate end,
                                    boolean acting) {
        load(personId);
        ReferenceData.Item position = reference.item("admin_position", positionCode).filter(ReferenceData.Item::active)
                .orElseThrow(() -> new DomainException.Invalid("unknown_reference", "admin_position:" + positionCode));
        var unit = org.find(unitId).orElseThrow(() -> new DomainException.NotFound("OrgUnit", unitId));
        List<String> allowedTypes = position.metaList("unitTypes");
        if (!allowedTypes.isEmpty() && !allowedTypes.contains(unit.unitType())) {
            throw new DomainException.Invalid("appointment_unit_type_mismatch", positionCode + "@" + unit.unitType());
        }
        // M2: an appointment grants its derived role — the caller must be allowed to grant that role on that scope
        position.metaString("role").ifPresent(role -> access.requireCanGrant(role,
                position.metaList("unitTypes").contains("core:rectorate") ? null : unitId));
        AdminAppointment a = appointments.save(new AdminAppointment(personId, positionCode, unitId, start, end, acting));
        audit.record(AuditEntry.of("appointment.add", "AdminAppointment", a.getId()).withSubject(personId)
                .withChanges(Map.of("position", positionCode, "unit", unitId.toString(), "start", start.toString(),
                        "acting", acting)));
        grantFromAppointment(a, position);
        return a;
    }

    /** M3: bound to the person in the path; M2: the caller must manage roles on the appointment's unit. */
    @Transactional
    void endAppointment(UUID personId, UUID appointmentId, LocalDate lastDay) {
        AdminAppointment a = appointments.findById(appointmentId).filter(x -> x.personId.equals(personId) && !x.isDeleted())
                .orElseThrow(() -> new DomainException.NotFound("AdminAppointment", appointmentId));
        boolean allowed = net.rdlultra.shared.security.CurrentUser.get()
                .map(p -> access.permits(p, net.rdlultra.access.Permission.ROLES_MANAGE, a.unitId)).orElse(true);
        if (!allowed) {
            throw new DomainException.Forbidden("forbidden", "access.roles.manage is not granted on the appointment unit");
        }
        if (lastDay.isBefore(a.startDate)) {
            throw new DomainException.Invalid("invalid_date_range", "end before start");
        }
        a.endDate = lastDay;
        access.endAssignmentsFrom(a.getId(), lastDay);
        audit.record(AuditEntry.of("appointment.end", "AdminAppointment", appointmentId).withSubject(a.personId)
                .withChanges(Map.of("end", lastDay.toString())));
    }

    /** Called when a person gets a user account: grant roles for appointments that are still running. */
    @Transactional
    void syncAppointmentRoles(UUID personId) {
        LocalDate today = LocalDate.now(clock);
        for (AdminAppointment a : appointments.findByPerson(personId)) {
            if ((a.endDate == null || !a.endDate.isBefore(today)) && !access.hasAssignmentFrom(a.getId())) {
                reference.item("admin_position", a.positionCode).ifPresent(p -> grantFromAppointment(a, p));
            }
        }
    }

    private void grantFromAppointment(AdminAppointment a, ReferenceData.Item position) {
        Optional<String> role = position.metaString("role");
        Optional<UserDirectory.UserSummary> user = users.findByPerson(a.personId);
        if (role.isEmpty() || user.isEmpty()) {
            return; // granted later by syncAppointmentRoles when the person gets an account
        }
        UUID scope = position.metaList("unitTypes").contains("core:rectorate") ? null : a.unitId;
        access.assignRole(user.get().id(), role.get(), scope, a.startDate, a.endDate,
                AccessService.AssignmentSource.APPOINTMENT, a.getId(),
                (a.acting ? "Vekâleten: " : "Görev: ") + a.positionCode);
    }

    // ---------------------------------------------------------------- identifiers

    @Transactional
    PersonIdentifier addIdentifier(UUID personId, String scheme, String rawValue, PersonIdentifier.Verification v,
                                   String source) {
        load(personId);
        ReferenceData.Item s = reference.item("identifier_scheme", scheme).filter(ReferenceData.Item::active)
                .orElseThrow(() -> new DomainException.Invalid("unknown_reference", "identifier_scheme:" + scheme));
        String value = normalizeIdentifier(scheme, rawValue);
        s.metaString("pattern").ifPresent(p -> {
            if (!Pattern.compile(p).matcher(value).matches()) {
                throw new DomainException.Invalid("identifier_format", scheme);
            }
        });
        if ("orcid".equals(scheme) && !orcidChecksumValid(value)) {
            throw new DomainException.Invalid("orcid_checksum", value);
        }
        identifiers.findByValue(scheme, value).ifPresent(existing -> {
            if (!existing.personId.equals(personId)) {
                throw new DomainException.Conflict("identifier_taken", scheme + ":" + value);
            }
        });
        PersonIdentifier id = identifiers.findByValue(scheme, value)
                .orElseGet(() -> identifiers.save(new PersonIdentifier(personId, scheme, value, v, source)));
        audit.record(AuditEntry.of("identifier.add", "PersonIdentifier", id.getId()).withSubject(personId)
                .withChanges(Map.of("scheme", scheme, "value", value)));
        events.publishEvent(new PeopleEvents.PersonChanged(personId));
        return id;
    }

    static String normalizeIdentifier(String scheme, String raw) {
        return "orcid".equals(scheme) ? net.rdlultra.shared.text.Identifiers.normalizeOrcid(raw) : raw.strip();
    }

    static boolean orcidChecksumValid(String orcid) {
        return net.rdlultra.shared.text.Identifiers.isValidOrcid(orcid);
    }

    private String uniqueSlug(String given, String family, UUID self) {
        String base = Slugs.slugify(given + " " + family, 120);
        String candidate = base;
        for (int i = 2; ; i++) {
            Optional<Person> clash = people.findBySlug(candidate);
            if (clash.isEmpty() || clash.get().getId().equals(self)) {
                return candidate;
            }
            candidate = base + "-" + i;
        }
    }
}
