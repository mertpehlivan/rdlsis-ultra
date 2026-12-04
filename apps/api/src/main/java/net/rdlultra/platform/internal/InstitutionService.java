package net.rdlultra.platform.internal;

import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.platform.InstitutionSetup;
import net.rdlultra.platform.SettingsData;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

interface InstitutionSettingsRepository extends JpaRepository<InstitutionSettings, UUID> {

    @Query("select s from InstitutionSettings s where s.deletedAt is null")
    Optional<InstitutionSettings> findCurrent();
}

@Service
@Transactional(readOnly = true)
class InstitutionService implements InstitutionInfo, InstitutionSetup {

    private final InstitutionSettingsRepository repo;
    private final AuditLog audit;
    private final Clock clock;

    InstitutionService(InstitutionSettingsRepository repo, AuditLog audit, Clock clock) {
        this.repo = repo;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public Optional<Institution> current() {
        return repo.findCurrent().map(InstitutionSettings::toView);
    }

    /** Creates the institution during installation (called by the setup module). */
    @Transactional
    @Override
    public Institution initialize(SettingsData data) {
        if (repo.findCurrent().isPresent()) {
            throw new net.rdlultra.shared.domain.DomainException.Conflict("setup_completed", "Institution already initialized");
        }
        data.validate();
        InstitutionSettings s = new InstitutionSettings(data);
        s.markSetupCompleted(Instant.now(clock));
        repo.save(s);
        audit.record(AuditEntry.of("institution.create", "Institution", s.getId()));
        return s.toView();
    }

    @Transactional
    public Institution update(SettingsData data) {
        InstitutionSettings s = repo.findCurrent().orElseThrow();
        data.validate();
        SettingsData before = s.toData();
        s.apply(data);
        audit.record(AuditEntry.of("institution.update", "Institution", s.getId())
                .withChanges(Map.of("before", before, "after", data)));
        return s.toView();
    }
}
