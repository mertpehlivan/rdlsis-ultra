package net.rdlultra.ops.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RFC 9457 problems for agent failures on the ops endpoints (same shape as the shared ProblemHandler: stable
 * {@code code}, translated by the panel). Agent extension members (lock holder, allow-list, field errors, phase of a
 * not-yet-implemented operation) are passed through; agent authentication details stay in the server log.
 */
@RestControllerAdvice(basePackageClasses = OpsExceptionHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class OpsExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(OpsExceptionHandler.class);

    private final OpsStore store;

    OpsExceptionHandler(OpsStore store) {
        this.store = store;
    }

    @ExceptionHandler(AgentException.class)
    ProblemDetail agent(AgentException e) {
        if (e.fromAgent() && e.agentStatus() == 401) {
            log.error("Host agent rejected the API's signature ({}): check ULTRA_AGENT_HMAC_KEY and the host clock",
                    e.agentCode());
        }
        HttpStatus status = HttpStatus.resolve(e.apiStatus());
        ProblemDetail pd = problem(status == null ? HttpStatus.BAD_GATEWAY : status, e.apiCode(),
                e.apiCode().equals("agent_auth_failed") ? "The API could not authenticate to the host agent" : e.getMessage());
        e.extensions().forEach(pd::setProperty);
        if ("lock_held".equals(e.apiCode())) {
            nameLockHolder(pd, e.extensions());
        }
        pd.setProperty("agentConfigured", !"agent_not_configured".equals(e.apiCode()));
        return pd;
    }

    /**
     * lock_held: the holder's requester as a display name ({@code requestedByName}, top level and inside {@code lock})
     * for {@code user:<uuid>} actors; break-glass CLI actors ({@code cli:<user>}) keep only the opaque reference.
     */
    @SuppressWarnings("unchecked")
    private void nameLockHolder(ProblemDetail pd, Map<String, Object> ext) {
        Object top = ext.get("requestedBy");
        Map<String, Object> lock = ext.get("lock") instanceof Map<?, ?> l ? new LinkedHashMap<>((Map<String, Object>) l) : null;
        Object inLock = lock == null ? null : lock.get("requestedBy");
        Object ref = top != null ? top : inLock;
        if (ref == null) {
            return;
        }
        String name;
        try {
            name = store.displayNames(List.of(String.valueOf(ref))).get(String.valueOf(ref));
        } catch (RuntimeException ex) { // the problem must still reach the panel
            log.debug("lock holder name lookup failed: {}", ex.getClass().getSimpleName());
            return;
        }
        if (top == null) {
            pd.setProperty("requestedBy", ref);
        }
        pd.setProperty("requestedByName", name);
        if (lock != null) {
            lock.putIfAbsent("requestedBy", ref);
            lock.put("requestedByName", name);
            pd.setProperty("lock", lock);
        }
    }

    @ExceptionHandler(OpsRules.NotRestartable.class)
    ProblemDetail notRestartable(OpsRules.NotRestartable e) {
        ProblemDetail pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, e.getCode(), e.getMessage());
        pd.setProperty("allowed", OpsRules.RESTARTABLE);
        return pd;
    }

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create("https://rdlultra.net/problems/" + code));
        pd.setTitle(code);
        pd.setProperty("code", code);
        return pd;
    }
}
