package net.rdlultra.people.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Researcher CV self-service for person-level CV data (Ş3 employment history, Ş4 contact details,
 * Ş5 language skills). The owner or a manager whose people.manage scope contains the person may write
 * (vekâleten düzenleme); every write is audited with the person as subject.
 */
@RestController
class PersonCvController {

    private final PeopleService service;
    private final PeopleAccess peopleAccess;

    PersonCvController(PeopleService service, PeopleAccess peopleAccess) {
        this.service = service;
        this.peopleAccess = peopleAccess;
    }

    // ------------------------------------------------------------ views & inputs

    record ContactView(String phone, String office, String website, boolean contactPublic) {
        static ContactView of(Person p) {
            return new ContactView(p.getPhone(), p.getOffice(), p.getWebsite(), p.isContactPublic());
        }
    }

    record EmploymentView(UUID id, long version, String employerName, String employerRor, String countryCode,
                          String positionTitle, String sectorCode, Short startYear, Short startMonth, Short endYear,
                          Short endMonth, String department, String dutyCategory, String institutionType,
                          String description, Boolean universityStaff) {
        static EmploymentView of(EmploymentHistory e) {
            return new EmploymentView(e.getId(), e.getVersion(), e.employerName, e.employerRor, e.countryCode,
                    e.positionTitle, e.sectorCode, e.startYear, e.startMonth, e.endYear, e.endMonth, e.department,
                    e.dutyCategory, e.institutionType, e.description, e.universityStaff);
        }
    }

    record LanguageView(UUID id, long version, String languageCode, boolean nativeSpeaker, String reading, String writing,
                        String speaking, String listening, String examCode, String examScore, LocalDate examDate,
                        String examPeriod) {
        static LanguageView of(LanguageSkill l) {
            return new LanguageView(l.getId(), l.getVersion(), l.languageCode, l.nativeSpeaker, l.reading, l.writing,
                    l.speaking, l.listening, l.examCode, l.examScore, l.examDate, l.examPeriod);
        }
    }

    /** T4 research area: free text per locale, keywords, optional OECD FORD code (list research_field). */
    record ResearchAreaView(UUID id, long version, net.rdlultra.shared.domain.LocalizedText area,
                            net.rdlultra.shared.domain.LocalizedText subArea, List<String> keywords,
                            String classificationCode, int sortOrder) {
        static ResearchAreaView of(ResearchArea r) {
            return new ResearchAreaView(r.getId(), r.getVersion(), r.area, r.subArea, List.of(r.keywords),
                    r.classificationCode, r.sortOrder);
        }
    }

    /** M7: profile and section visibility on the public site (contact visibility lives in ContactView). */
    record VisibilityView(boolean publicProfile, boolean employmentPublic, boolean languagesPublic,
                          boolean researchAreasPublic, boolean contactPublic) {
        static VisibilityView of(Person p) {
            return new VisibilityView(p.isPublicProfile(), p.isEmploymentPublic(), p.isLanguagesPublic(),
                    p.isResearchAreasPublic(), p.isContactPublic());
        }
    }

    record VisibilityInput(Boolean publicProfile, Boolean employmentPublic, Boolean languagesPublic,
                           Boolean researchAreasPublic) {
    }

    record ResearchAreaInput(@jakarta.validation.constraints.NotNull net.rdlultra.shared.domain.LocalizedText area,
                             net.rdlultra.shared.domain.LocalizedText subArea,
                             @Size(max = 50) List<@Size(max = 200) String> keywords,
                             @Size(max = 128) String classificationCode, Integer sortOrder, Long version) {
        PeopleService.ResearchAreaData data() {
            return new PeopleService.ResearchAreaData(area, subArea, keywords, classificationCode, sortOrder);
        }
    }

    /** {@code photoVersion}: first 12 hex digits of the current photo's SHA-256, null without a photo. */
    record CvView(UUID personId, ContactView contact, List<EmploymentView> employment, List<LanguageView> languageSkills,
                  List<ResearchAreaView> researchAreas, VisibilityView visibility, String photoVersion) {
    }

    record ContactInput(@Size(max = 50) String phone, @Size(max = 200) String office,
                        @Size(max = 500) @Pattern(regexp = "^(https?://\\S+)?$") String website, Boolean contactPublic) {
    }

    record EmploymentInput(@NotBlank @Size(max = 300) String employerName, @Size(max = 64) String employerRor,
                           @Size(min = 2, max = 2) String countryCode, @Size(max = 300) String positionTitle,
                           String sectorCode, @Min(1900) @Max(2200) Short startYear, @Min(1) @Max(12) Short startMonth,
                           @Min(1900) @Max(2200) Short endYear, @Min(1) @Max(12) Short endMonth, Long version,
                           @Size(max = 300) String department, String dutyCategory, String institutionType,
                           @Size(max = 4000) String description, Boolean universityStaff) {
        PeopleService.EmploymentData data() {
            return new PeopleService.EmploymentData(employerName, employerRor, countryCode, positionTitle, sectorCode,
                    startYear, startMonth, endYear, endMonth, department, dutyCategory, institutionType, description,
                    universityStaff);
        }
    }

    record LanguageInput(@NotBlank @Size(max = 16) String languageCode, Boolean nativeSpeaker,
                         @Pattern(regexp = "^[ABC][12]$") String reading, @Pattern(regexp = "^[ABC][12]$") String writing,
                         @Pattern(regexp = "^[ABC][12]$") String speaking, @Pattern(regexp = "^[ABC][12]$") String listening,
                         String examCode, @Size(max = 32) String examScore, LocalDate examDate, Long version,
                         @Size(max = 64) String examPeriod) {
        PeopleService.LanguageData data() {
            return new PeopleService.LanguageData(languageCode, Boolean.TRUE.equals(nativeSpeaker), reading, writing,
                    speaking, listening, examCode, examScore, examDate, examPeriod);
        }
    }

    // ------------------------------------------------------------ endpoints

    @GetMapping("/api/v1/me/cv")
    CvView mine() {
        UUID personId = CurrentUser.require().personId();
        if (personId == null) {
            throw new DomainException.Invalid("no_person_profile", "The account is not linked to a person");
        }
        return view(personId);
    }

    @GetMapping("/api/v1/people/{personId}/cv")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    CvView get(@PathVariable UUID personId) {
        return view(personId);
    }

    @PutMapping("/api/v1/people/{personId}/contact")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    ContactView contact(@PathVariable UUID personId, @Valid @RequestBody ContactInput in) {
        return ContactView.of(service.updateContact(personId, new PeopleService.Contact(in.phone(), in.office(),
                in.website(), Boolean.TRUE.equals(in.contactPublic())), owner(personId)));
    }

    @PostMapping("/api/v1/people/{personId}/employment")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    EmploymentView addEmployment(@PathVariable UUID personId, @Valid @RequestBody EmploymentInput in) {
        return EmploymentView.of(service.saveEmployment(personId, null, null, in.data(), owner(personId)));
    }

    @PutMapping("/api/v1/people/{personId}/employment/{id}")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    EmploymentView updateEmployment(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody EmploymentInput in) {
        return EmploymentView.of(service.saveEmployment(personId, id, required(in.version()), in.data(), owner(personId)));
    }

    @DeleteMapping("/api/v1/people/{personId}/employment/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    void removeEmployment(@PathVariable UUID personId, @PathVariable UUID id) {
        service.removeEmployment(personId, id, owner(personId));
    }

    @PostMapping("/api/v1/people/{personId}/languages")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    LanguageView addLanguage(@PathVariable UUID personId, @Valid @RequestBody LanguageInput in) {
        return LanguageView.of(service.saveLanguage(personId, null, null, in.data(), owner(personId)));
    }

    @PutMapping("/api/v1/people/{personId}/languages/{id}")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    LanguageView updateLanguage(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody LanguageInput in) {
        return LanguageView.of(service.saveLanguage(personId, id, required(in.version()), in.data(), owner(personId)));
    }

    @PostMapping("/api/v1/people/{personId}/research-areas")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    ResearchAreaView addResearchArea(@PathVariable UUID personId, @Valid @RequestBody ResearchAreaInput in) {
        return ResearchAreaView.of(service.saveResearchArea(personId, null, null, in.data(), owner(personId)));
    }

    @PutMapping("/api/v1/people/{personId}/research-areas/{id}")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    ResearchAreaView updateResearchArea(@PathVariable UUID personId, @PathVariable UUID id,
                                        @Valid @RequestBody ResearchAreaInput in) {
        return ResearchAreaView.of(service.saveResearchArea(personId, id, required(in.version()), in.data(), owner(personId)));
    }

    @DeleteMapping("/api/v1/people/{personId}/research-areas/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    void removeResearchArea(@PathVariable UUID personId, @PathVariable UUID id) {
        service.removeResearchArea(personId, id, owner(personId));
    }

    /** M7: the person decides whether the profile and its sections are public. */
    @PutMapping("/api/v1/people/{personId}/visibility")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    VisibilityView visibility(@PathVariable UUID personId, @Valid @RequestBody VisibilityInput in) {
        return VisibilityView.of(service.updateVisibility(personId, in.publicProfile(), in.employmentPublic(),
                in.languagesPublic(), in.researchAreasPublic(), owner(personId)));
    }

    /** Updates use optimistic locking: the client sends the version it edited. */
    static long required(Long version) {
        if (version == null) {
            throw new net.rdlultra.shared.domain.DomainException.Invalid("version_required", "version");
        }
        return version;
    }

    @DeleteMapping("/api/v1/people/{personId}/languages/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    void removeLanguage(@PathVariable UUID personId, @PathVariable UUID id) {
        service.removeLanguage(personId, id, owner(personId));
    }

    private boolean owner(UUID personId) {
        return !peopleAccess.isOnBehalf(personId);
    }

    private CvView view(UUID personId) {
        Person p = service.load(personId);
        return new CvView(personId, ContactView.of(p),
                service.employmentOf(personId).stream().map(EmploymentView::of).toList(),
                service.languagesOf(personId).stream().map(LanguageView::of).toList(),
                service.researchAreasOf(personId).stream().map(ResearchAreaView::of).toList(), VisibilityView.of(p),
                p.getPhotoObjectKey() == null ? null : p.getPhotoObjectKey().substring(0, Math.min(12, p.getPhotoObjectKey().length())));
    }
}
