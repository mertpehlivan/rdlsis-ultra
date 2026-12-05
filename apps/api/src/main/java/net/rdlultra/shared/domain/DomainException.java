package net.rdlultra.shared.domain;

/** Business rule violation with a stable machine-readable code (translated on the client). */
public class DomainException extends RuntimeException {

    private final String code;

    public DomainException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static class NotFound extends DomainException {
        public NotFound(String entity, Object id) {
            super("not_found", entity + " not found: " + id);
        }
    }

    public static class Conflict extends DomainException {
        public Conflict(String code, String message) {
            super(code, message);
        }
    }

    public static class Forbidden extends DomainException {
        public Forbidden(String code, String message) {
            super(code, message);
        }
    }

    /** Field-level validation failure from the form engine: list of {path, code}. */
    public static class ValidationFailed extends DomainException {
        private final transient java.util.List<java.util.Map<String, String>> errors;

        public ValidationFailed(java.util.List<java.util.Map<String, String>> errors) {
            super("validation_failed", "Record validation failed");
            this.errors = errors;
        }

        public java.util.List<java.util.Map<String, String>> errors() {
            return errors;
        }
    }

    /** Too many requests from one client or for one address (HTTP 429). */
    public static class RateLimited extends DomainException {
        /** Seconds until the window resets ({@code Retry-After}); null when unknown. */
        private final Long retryAfterSeconds;

        public RateLimited(String code, String message) {
            this(code, message, null);
        }

        public RateLimited(String code, String message, Long retryAfterSeconds) {
            super(code, message);
            this.retryAfterSeconds = retryAfterSeconds == null ? null : Math.max(1L, retryAfterSeconds);
        }

        public Long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    /** An operation failed for a reason that is not the caller's fault (HTTP 500 with a stable, safe code). */
    public static class Failed extends DomainException {
        public Failed(String code, String message) {
            super(code, message);
        }
    }

    public static class Invalid extends DomainException {
        /** Optional field errors ({@code [{field, message}]}), rendered as the problem member {@code errors}. */
        private final transient java.util.List<java.util.Map<String, String>> errors;

        public Invalid(String code, String message) {
            this(code, message, null);
        }

        public Invalid(String code, String message, java.util.List<java.util.Map<String, String>> errors) {
            super(code, message);
            this.errors = errors;
        }

        public java.util.List<java.util.Map<String, String>> errors() {
            return errors;
        }
    }
}
