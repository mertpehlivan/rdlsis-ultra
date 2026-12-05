package net.rdlultra.shared.web;

import jakarta.validation.ConstraintViolationException;
import net.rdlultra.shared.domain.DomainException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * RFC 9457 Problem Details for every error. {@code code} is a stable key the web app
 * translates; {@code detail} is for logs and developers, never shown verbatim to users.
 */
@RestControllerAdvice
public class ProblemHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);

    @ExceptionHandler(DomainException.NotFound.class)
    ProblemDetail notFound(DomainException e) {
        return problem(HttpStatus.NOT_FOUND, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(DomainException.Conflict.class)
    ProblemDetail conflict(DomainException e) {
        return problem(HttpStatus.CONFLICT, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(DomainException.Forbidden.class)
    ProblemDetail forbidden(DomainException e) {
        return problem(HttpStatus.FORBIDDEN, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(DomainException.ValidationFailed.class)
    ProblemDetail validationFailed(DomainException.ValidationFailed e) {
        ProblemDetail pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, "validation_failed", e.getMessage());
        pd.setProperty("errors", e.errors());
        return pd;
    }

    @ExceptionHandler(DomainException.Invalid.class)
    ProblemDetail invalid(DomainException e) {
        ProblemDetail pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, e.getCode(), e.getMessage());
        if (e instanceof DomainException.Invalid i && i.errors() != null && !i.errors().isEmpty()) {
            pd.setProperty("errors", i.errors());
        }
        return pd;
    }

    /** 429 with {@code Retry-After} (seconds until the window resets) and {@code retryAfterSeconds} in the body. */
    @ExceptionHandler(DomainException.RateLimited.class)
    org.springframework.http.ResponseEntity<ProblemDetail> rateLimited(DomainException.RateLimited e) {
        ProblemDetail pd = problem(HttpStatus.TOO_MANY_REQUESTS, e.getCode(), e.getMessage());
        var response = org.springframework.http.ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS);
        if (e.retryAfterSeconds() != null) {
            pd.setProperty("retryAfterSeconds", e.retryAfterSeconds());
            response.header(org.springframework.http.HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()));
        }
        return response.body(pd);
    }

    @ExceptionHandler(DomainException.Failed.class)
    ProblemDetail failed(DomainException e) {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(DomainException.class)
    ProblemDetail domain(DomainException e) {
        return problem(HttpStatus.BAD_REQUEST, e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException e) {
        ProblemDetail pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, "validation_failed", "Request validation failed");
        List<Map<String, String>> errors = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of("field", fe.getField(), "code", String.valueOf(fe.getCode())))
                .toList();
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail constraint(ConstraintViolationException e) {
        ProblemDetail pd = problem(HttpStatus.UNPROCESSABLE_CONTENT, "validation_failed", "Request validation failed");
        pd.setProperty("errors", e.getConstraintViolations().stream()
                .map(v -> Map.of("field", v.getPropertyPath().toString(), "code", v.getMessageTemplate()))
                .toList());
        return pd;
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ProblemDetail unreadable(org.springframework.http.converter.HttpMessageNotReadableException e) {
        return problem(HttpStatus.BAD_REQUEST, "malformed_request", "Request body could not be read");
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ProblemDetail typeMismatch(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException e) {
        return problem(HttpStatus.BAD_REQUEST, "malformed_request", "Invalid parameter: " + e.getName());
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail stale(OptimisticLockingFailureException e) {
        return problem(HttpStatus.CONFLICT, "stale_version", "The record was changed by someone else");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail denied(AccessDeniedException e) {
        return problem(HttpStatus.FORBIDDEN, "forbidden", "Access denied");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Unhandled error", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "Unexpected error");
    }

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create("https://rdlultra.net/problems/" + code));
        pd.setTitle(code);
        pd.setProperty("code", code);
        return pd;
    }
}
