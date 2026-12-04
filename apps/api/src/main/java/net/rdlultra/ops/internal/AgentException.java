package net.rdlultra.ops.internal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A failed agent call, mapped to the API's problem vocabulary by {@link OpsExceptionHandler}: agent problems keep
 * their stable {@code code} (the panel translates it), except authentication failures (a configuration problem of
 * this installation, never the user's) and agent-internal errors, which become 502 {@code agent_auth_failed} /
 * {@code agent_internal}. Transport failures are 503 {@code agent_unreachable} / 504 {@code agent_timeout};
 * a missing configuration is 503 {@code agent_not_configured}.
 */
class AgentException extends RuntimeException {

    /** Problem extension members passed through to the panel (agent-protocol §3). */
    static final Set<String> PASSED_EXTENSIONS = Set.of("lock", "allowed", "errors", "operation", "phase", "jobId",
            "acquiredAt", "requestedBy");

    private final int agentStatus;
    private final String agentCode;
    private final boolean fromAgent;
    private final transient Map<String, Object> extensions;

    AgentException(int agentStatus, String agentCode, String detail, boolean fromAgent, Map<String, Object> extensions) {
        super(detail);
        this.agentStatus = agentStatus;
        this.agentCode = agentCode;
        this.fromAgent = fromAgent;
        this.extensions = extensions == null ? Map.of() : Map.copyOf(filter(extensions));
    }

    static AgentException notConfigured() {
        return new AgentException(503, "agent_not_configured", "The host agent is not configured (app.ops.agent.*)", false, null);
    }

    static AgentException unreachable(String detail) {
        return new AgentException(503, "agent_unreachable", detail, false, null);
    }

    static AgentException timeout() {
        return new AgentException(504, "agent_timeout", "The host agent did not answer in time", false, null);
    }

    static AgentException badResponse(String detail) {
        return new AgentException(502, "agent_bad_response", detail, false, null);
    }

    private static Map<String, Object> filter(Map<String, Object> ext) {
        Map<String, Object> m = new LinkedHashMap<>();
        ext.forEach((k, v) -> {
            if (PASSED_EXTENSIONS.contains(k) && v != null) {
                m.put(k, v);
            }
        });
        return m;
    }

    /** Status/code the agent answered (or the transport status for API-side failures). */
    int agentStatus() {
        return agentStatus;
    }

    String agentCode() {
        return agentCode;
    }

    boolean fromAgent() {
        return fromAgent;
    }

    Map<String, Object> extensions() {
        return extensions;
    }

    /** HTTP status the API answers with. */
    int apiStatus() {
        if (!fromAgent) {
            return agentStatus;
        }
        if (agentStatus == 401 || agentStatus >= 500 && agentStatus != 501 && agentStatus != 502 && agentStatus != 503) {
            return 502;
        }
        return agentStatus;
    }

    /** Stable code the API answers with. */
    String apiCode() {
        if (!fromAgent) {
            return agentCode;
        }
        if (agentStatus == 401) {
            return "agent_auth_failed"; // wrong key or clock: an installation problem, details stay in the server log
        }
        if (agentStatus == 500) {
            return "agent_internal";
        }
        return agentCode == null || agentCode.isBlank() ? "agent_error" : agentCode;
    }
}
