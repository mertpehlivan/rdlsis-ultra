package net.rdlultra.ops.internal;

import net.rdlultra.platform.InstitutionInfo;
import net.rdlultra.shared.domain.DomainException;
import net.rdlultra.shared.json.Json;
import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Migration package (O7, kurulum-yonetimi §8, agent-protocol §5.9): the agent job {@code migration.export} writes one
 * passphrase-encrypted, HMAC-signed package (full backup, configuration, bootstrap secrets, certificates, erasure
 * ledger) that {@code install.sh --restore} restores on a new server. In the panel it is a four-eyes operation (K30):
 * MFA, the typed confirmation "TAŞIMA PAKETİ &lt;institution short name&gt;" and a passphrase of at least 12
 * characters, which is sealed with the request and handed to the agent only when the second administrator approves.
 * The package is downloaded with GET jobs/{id}/artifact (24 h on the server).
 */
@Service
class MigrationOpsService {

    static final int PASSPHRASE_MIN = 12;
    static final int PASSPHRASE_MAX_BYTES = 1024;

    private final OpsService ops;
    private final OpsStore jobs;
    private final AgentClient agent;
    private final InstitutionInfo institution;
    private final boolean mfaRequired;

    MigrationOpsService(OpsService ops, OpsStore jobs, AgentClient agent, InstitutionInfo institution,
                        @Value("${app.security.require-mfa-for-privileged:true}") boolean mfaRequired) {
        this.ops = ops;
        this.jobs = jobs;
        this.agent = agent;
        this.institution = institution;
        this.mfaRequired = mfaRequired;
    }

    /** GET migration: agent package state (imported / pending), recent export requests and the confirmation words. */
    Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("agentConfigured", agent.configured());
        if (agent.configured()) {
            try {
                JsonNode st = agent.get("/v1/migration", Map.of());
                m.put("agent", Json.read(Json.write(st), Map.class));
            } catch (AgentException e) {
                m.put("agentError", Map.of("code", e.apiCode(), "message", String.valueOf(e.getMessage())));
            }
        }
        m.put("exports", jobs.list(null, "migration.export", false, 0, 10));
        m.put("open", jobs.openOfType("migration.export"));
        m.put("confirmation", OpsRules.MIGRATION_WORDS);
        m.put("passphraseMin", PASSPHRASE_MIN);
        m.put("shortName", institution.current().map(InstitutionInfo.Institution::shortName).orElse(null));
        return m;
    }

    /** POST approvals {type: migration.export, passphrase, reason, confirmation}. */
    Map<String, Object> requestExport(Map<String, Object> params, String passphrase, String reason, String confirmation) {
        UltraPrincipal me = CurrentUser.require();
        if (mfaRequired && !me.mfaVerified()) {
            throw new DomainException.Forbidden("mfa_required", "A migration package needs an MFA-verified session");
        }
        if (params != null && !params.isEmpty()) {
            throw new DomainException.Invalid("invalid_params", "migration.export has no parameters");
        }
        String shortName = institution.current().map(InstitutionInfo.Institution::shortName).orElse(null);
        if (!OpsRules.migrationConfirmed(confirmation, shortName)) {
            throw new DomainException.Invalid("confirmation_mismatch", "Type the confirmation exactly: TAŞIMA PAKETİ"
                    + (shortName == null || shortName.isBlank() ? "" : " " + shortName.strip()));
        }
        checkPassphrase(passphrase);
        ops.requireAgent();
        if (jobs.openOfType("migration.export") != null) {
            throw new DomainException.Conflict("migration_export_open",
                    "A migration package request is already open; decide or withdraw it first");
        }
        return ops.requestApproval("migration.export", Map.of(), reason, confirmation, passphrase);
    }

    /** Same rule as the agent (ValidatePassphrase): at least 12 characters besides whitespace, at most 1024 bytes. */
    static void checkPassphrase(String passphrase) {
        if (passphrase == null || passphrase.strip().codePointCount(0, passphrase.strip().length()) < PASSPHRASE_MIN) {
            throw new DomainException.Invalid("passphrase_too_short",
                    "The package passphrase must be at least " + PASSPHRASE_MIN + " characters");
        }
        if (passphrase.getBytes(StandardCharsets.UTF_8).length > PASSPHRASE_MAX_BYTES) {
            throw new DomainException.Invalid("passphrase_too_long", "The package passphrase is longer than 1024 bytes");
        }
    }
}
