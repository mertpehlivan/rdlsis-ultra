package net.rdlultra.setup.internal;

import net.rdlultra.access.AccessService;
import net.rdlultra.access.SystemRoles;
import net.rdlultra.audit.AuditEntry;
import net.rdlultra.audit.AuditLog;
import net.rdlultra.identity.UserDirectory;
import net.rdlultra.platform.InstitutionSetup;
import net.rdlultra.platform.SettingsData;
import net.rdlultra.shared.crypto.Hashing;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.domain.Ids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

interface SetupStateRepository extends JpaRepository<SetupState, Short> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from SetupState s where s.id = 1")
    java.util.Optional<SetupState> lockState();
}

/**
 * One-time installation. The setup endpoint only works with a token that is either provided by
 * the operator (APP_SETUP_TOKEN) or generated at first start and written to the server log.
 * After completion the endpoint is permanently closed (rdl-sis left setup endpoints open).
 */
@Service
@Order(20)
class SetupService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SetupService.class);

    private final SetupStateRepository states;
    private final InstitutionSetup institutions;
    private final UserDirectory users;
    private final AccessService access;
    private final AuditLog audit;
    private final Clock clock;
    private final String configuredToken;
    private final String tokenFile;
    private final net.rdlultra.records.CatalogSetup catalog;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final boolean installCatalog;
    private final SetupWizardService wizard;

    SetupService(SetupStateRepository states, InstitutionSetup institutions, UserDirectory users,
                 AccessService access, AuditLog audit, Clock clock,
                 @Value("${app.security.setup-token:}") String configuredToken,
                 @Value("${app.security.setup-token-file:}") String tokenFile,
                 net.rdlultra.records.CatalogSetup catalog,
                 org.springframework.transaction.PlatformTransactionManager txManager,
                 @Value("${app.setup.install-catalog:true}") boolean installCatalog, SetupWizardService wizard) {
        this.wizard = wizard;
        this.tokenFile = tokenFile;
        this.catalog = catalog;
        this.tx = new org.springframework.transaction.support.TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.installCatalog = installCatalog;
        this.states = states;
        this.institutions = institutions;
        this.users = users;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
        this.configuredToken = configuredToken;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        SetupState state = states.findById((short) 1).orElseGet(() -> states.save(new SetupState()));
        if (state.isCompleted()) {
            return;
        }
        String token = configuredToken == null || configuredToken.isBlank() ? Ids.newSecretToken() : configuredToken;
        state.issueToken(Hashing.sha256Hex(token), Instant.now(clock));
        if (configuredToken == null || configuredToken.isBlank()) {
            // L10: the token never goes to the (shipped, aggregated) log — it is written to an owner-only file
            java.nio.file.Path file = writeTokenFile(token);
            log.warn("RDL Ultra is not set up yet. A one-time setup token was written to {} (starts with {}…).",
                    file, token.substring(0, 4));
        } else {
            log.warn("RDL Ultra is not set up yet. Use the configured APP_SETUP_TOKEN to complete setup.");
        }
    }

    @Transactional(readOnly = true)
    boolean tokenValid(String token) {
        return states.findById((short) 1)
                .filter(s -> !s.isCompleted() && s.getTokenHash() != null && token != null)
                .map(s -> Hashing.constantTimeEquals(s.getTokenHash(), Hashing.sha256Hex(token)))
                .orElse(false);
    }

    @Transactional(readOnly = true)
    boolean isCompleted() {
        return states.findById((short) 1).map(SetupState::isCompleted).orElse(false);
    }

    /** Setup token file: {@code app.security.setup-token-file}, else {@code <tmp>/rdlultra-setup-token}; mode 0600. */
    private java.nio.file.Path writeTokenFile(String token) {
        java.nio.file.Path file = java.nio.file.Path.of(tokenFile == null || tokenFile.isBlank()
                ? System.getProperty("java.io.tmpdir") + "/rdlultra-setup-token" : tokenFile);
        try {
            java.nio.file.Files.deleteIfExists(file);
            try {
                java.nio.file.Files.createFile(file, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
            } catch (UnsupportedOperationException e) {
                java.nio.file.Files.createFile(file); // non-POSIX file system (developer machines)
            }
            java.nio.file.Files.writeString(file, token + System.lineSeparator());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot write the setup token file " + file
                    + " (set APP_SETUP_TOKEN or app.security.setup-token-file)", e);
        }
        return file;
    }

    record CatalogueReport(String region, int installed, int skipped, List<String> failed, String error) {
    }

    /**
     * Result of a completed setup; the enrolment token lets the first administrator enrol MFA (M5). {@code finishTicket}
     * (shown once) opens the wizard's summary and first backup for 2 h; {@code checks} are the wizard's test results;
     * {@code configJobId} = config.apply of the draft's backup policy (null when unchanged).
     */
    record SetupResult(boolean completed, CatalogueReport catalogue, String adminMfaEnrolmentToken, String finishTicket,
                       Map<String, Object> checks, String siteUrl, UUID configJobId) {
    }

    /**
     * Completes the installation, then (outside the setup transaction) installs the region's default catalogue
     * (T1). A catalogue failure is reported and audited; the installation stays completed.
     */
    SetupResult completeAndInstall(String token, SettingsData institution, String adminEmail, String adminName,
                                   String adminPassword) {
        UUID adminId = tx.execute(s -> complete(token, institution, adminEmail, adminName, adminPassword));
        String enrolment = tx.execute(s -> users.issueMfaEnrolmentToken(adminId));
        CatalogueReport report = null;
        if (installCatalog) {
            report = installCatalogue(institution.regionProfile());
        }
        SetupWizardService.Finish finish = null;
        try {
            finish = wizard.afterCompletion(adminId);
        } catch (RuntimeException e) {
            log.error("Applying the setup wizard drafts failed; the installation stays completed", e);
        }
        return new SetupResult(true, report, enrolment, finish == null ? null : finish.ticket(),
                finish == null ? Map.of() : finish.checks(), finish == null ? null : finish.siteUrl(),
                finish == null ? null : finish.configJobId());
    }

    private CatalogueReport installCatalogue(String region) {
        CatalogueReport report;
        try {
            var r = catalog.installDefault(region);
            report = new CatalogueReport(region, r.installed().size(), r.skipped().size(), r.failed(), null);
        } catch (RuntimeException e) {
            log.error("Default catalogue installation failed during setup", e);
            report = new CatalogueReport(region, 0, 0, List.of(), "catalogue_install_failed");
        }
        CatalogueReport fin = report;
        tx.executeWithoutResult(s -> audit.record(AuditEntry.of("setup.catalogue_install", "Installation", "1")
                .withChanges(Map.of("region", fin.region(), "installed", fin.installed(), "failed", fin.failed(),
                        "error", String.valueOf(fin.error())))));
        return report;
    }

    UUID complete(String token, SettingsData institution, String adminEmail, String adminName, String adminPassword) {
        // L10: row lock — two concurrent completions are serialised and the second sees "completed"
        SetupState state = states.lockState()
                .orElseThrow(() -> new DomainException.Forbidden("setup_unavailable", "Setup not initialized"));
        if (state.isCompleted()) {
            throw new DomainException.Forbidden("setup_completed", "Setup already completed");
        }
        if (token == null || state.getTokenHash() == null
                || !Hashing.constantTimeEquals(state.getTokenHash(), Hashing.sha256Hex(token))) {
            throw new DomainException.Forbidden("setup_token_invalid", "Invalid setup token");
        }
        institutions.initialize(institution);
        var admin = users.createActive(adminEmail, adminName, institution.defaultLocale(), adminPassword);
        access.assignRole(admin.id(), SystemRoles.SYSTEM_ADMIN, null, LocalDate.now(clock), null,
                AccessService.AssignmentSource.SETUP, null, "Installation");
        state.complete(Instant.now(clock));
        audit.record(AuditEntry.of("setup.complete", "Installation", "1"));
        return admin.id();
    }
}
