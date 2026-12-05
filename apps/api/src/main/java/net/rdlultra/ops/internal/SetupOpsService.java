package net.rdlultra.ops.internal;

import net.rdlultra.ops.SetupOps;
import net.rdlultra.shared.json.Json;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** {@link SetupOps}: what the setup wizard may run through the host agent (origin setup, no requesting user). */
@Service
class SetupOpsService implements SetupOps {

    private static final String REASON = "setup wizard";

    private final ConfigOpsService config;
    private final BackupOpsService backups;
    private final OpsService ops;
    private final OpsStore jobs;
    private final AgentClient agent;

    SetupOpsService(ConfigOpsService config, BackupOpsService backups, OpsService ops, OpsStore jobs, AgentClient agent) {
        this.config = config;
        this.backups = backups;
        this.ops = ops;
        this.jobs = jobs;
        this.agent = agent;
    }

    @Override
    public boolean agentConfigured() {
        return agent.configured();
    }

    @Override
    public String serverIp() {
        return config.serverIp();
    }

    @Override
    public String siteUrl() {
        config.activeOrSeed();
        return config.siteUrl();
    }

    @Override
    public Map<String, Object> infrastructure() {
        ConfigStore.Version v = config.activeOrSeed();
        if (v == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", v.version());
        m.put("settings", v.settings());
        return m;
    }

    private Map<String, Object> withSite(Map<String, Object> site, Map<String, Object> tls) {
        ConfigStore.Version v = config.activeOrSeed();
        Map<String, Object> doc = new LinkedHashMap<>(v == null ? ConfigOpsService.defaults() : v.settings());
        if (site != null) {
            doc.put("site", site);
        }
        if (tls != null) {
            doc.put("tls", tls);
        }
        return doc;
    }

    @Override
    public Map<String, Object> previewSite(Map<String, Object> site, Map<String, Object> tls) {
        return agentCall(() -> config.preview(withSite(site, tls)));
    }

    @Override
    public Map<String, Object> applySite(Map<String, Object> site, Map<String, Object> tls, String expectSha256) {
        return agentCall(() -> jobAnswer(config.start(withSite(site, tls), expectSha256,
                REASON + ": site address and TLS", null, "setup", null)));
    }

    @Override
    @SuppressWarnings("unchecked")
    public UUID applyBackupPolicy(String time, int retentionDays) {
        return agentCall(() -> backupPolicy(time, retentionDays));
    }

    @SuppressWarnings("unchecked")
    private UUID backupPolicy(String time, int retentionDays) {
        if (!agent.configured()) {
            return null;
        }
        ConfigStore.Version v = config.activeOrSeed();
        if (v == null) {
            return null;
        }
        Map<String, Object> backup = v.settings().get("backup") instanceof Map<?, ?> b
                ? new LinkedHashMap<>((Map<String, Object>) b) : new LinkedHashMap<>();
        boolean same = Objects.equals(backup.get("time"), time) && backup.get("retentionDays") instanceof Number n
                && n.intValue() == retentionDays;
        if (same) {
            return null;
        }
        backup.put("time", time);
        backup.put("retentionDays", retentionDays);
        Map<String, Object> doc = new LinkedHashMap<>(v.settings());
        doc.put("backup", backup);
        Map<String, Object> preview = config.preview(doc);
        JsonNode render = (JsonNode) preview.get("render");
        if (render == null || !render.path("valid").asBoolean(false)) {
            throw new net.rdlultra.shared.domain.DomainException.Invalid("invalid_settings",
                    "The backup policy could not be validated by the host agent",
                    List.of(Map.of("field", "backup", "message", "invalid")));
        }
        Map<String, Object> r = config.start(doc, OpsService.text(render, "baseSha256"), REASON + ": backup policy", null,
                "setup", null);
        return (UUID) jobAnswer(r).get("jobId");
    }

    @Override
    public void saveOffsite(Map<String, Object> target, Map<String, String> secrets) {
        Object kind = target.get("kind");
        OffsiteConfig.S3 s3 = target.get("s3") == null ? null : Json.read(Json.write(target.get("s3")), OffsiteConfig.S3.class);
        OffsiteConfig.Sftp sftp = target.get("sftp") == null ? null
                : Json.read(Json.write(target.get("sftp")), OffsiteConfig.Sftp.class);
        OffsiteConfig.Secrets sec = secrets == null || secrets.isEmpty() ? null
                : Json.read(Json.write(secrets), OffsiteConfig.Secrets.class);
        Integer retention = target.get("retentionDays") instanceof Number n ? n.intValue() : null;
        backups.saveOffsite(new BackupOpsService.OffsiteInput(true, kind == null ? null : kind.toString(), s3, sftp, retention,
                sec, null), null, REASON + ": offsite target");
    }

    @Override
    public boolean offsiteStored() {
        return backups.offsiteStored();
    }

    @Override
    public UUID testOffsite() {
        return agentCall(backups::testOffsiteForSetup);
    }

    @Override
    public UUID firstBackup() {
        return agentCall(() -> ops.submitAs("backup.run", Map.of(), REASON + ": first backup", "ops.backup.run", null,
                "setup", true));
    }

    @Override
    public Map<String, Object> job(UUID id) {
        Map<String, Object> row = jobs.row(id).orElse(null);
        if (row == null || !"setup".equals(row.get("origin"))) {
            return null;
        }
        Map<String, Object> v = ops.jobView(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("type", v.get("type"));
        m.put("state", v.get("state"));
        List<Map<String, Object>> steps = new ArrayList<>();
        if (v.get("agentJob") instanceof JsonNode live) {
            for (JsonNode s : live.path("steps")) {
                Map<String, Object> st = new LinkedHashMap<>();
                st.put("name", OpsService.text(s, "name"));
                st.put("status", OpsService.text(s, "status"));
                steps.add(st);
            }
        }
        m.put("steps", steps);
        m.put("errorCode", v.get("errorCode"));
        m.put("errorDetail", v.get("errorDetail"));
        m.put("result", v.get("result"));
        return m;
    }

    private static <T> T agentCall(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (AgentException e) {
            throw new AgentProblem(e.apiStatus(), e.apiCode(), e.getMessage());
        }
    }

    private static Map<String, Object> jobAnswer(Map<String, Object> started) {
        Object job = started.get("job");
        Object id = job instanceof Map<?, ?> j ? j.get("id") : null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", id instanceof UUID u ? u : id == null ? null : UUID.fromString(id.toString()));
        m.put("version", started.get("version"));
        return m;
    }
}
