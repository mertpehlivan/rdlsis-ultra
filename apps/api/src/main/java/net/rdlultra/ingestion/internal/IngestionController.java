package net.rdlultra.ingestion.internal;

import net.rdlultra.shared.json.Rows;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import net.rdlultra.people.PeopleAuthorization;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
class IngestionController {

    private final HarvestService harvest;
    private final InboxService inbox;
    private final MawClient maw;
    private final PeopleAuthorization peopleAuth;
    private final JdbcTemplate jdbc;

    IngestionController(HarvestService harvest, InboxService inbox, MawClient maw, PeopleAuthorization peopleAuth,
                        JdbcTemplate jdbc) {
        this.harvest = harvest;
        this.inbox = inbox;
        this.maw = maw;
        this.peopleAuth = peopleAuth;
        this.jdbc = jdbc;
    }

    record ApproveRequest(Integer authorPosition) {
    }

    record RejectRequest(@NotNull InboxService.RejectReason reason, String note) {
    }

    record ReasonRequest(@NotBlank String reason) {
    }

    record RegisterRequest(List<UUID> personIds) {
    }

    // ---------------------------------------------------------------- researcher (or manager acting for them)

    @PostMapping("/api/v1/people/{personId}/harvest")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, Object> requestHarvest(@PathVariable UUID personId) {
        require(personId);
        return Map.of("requestId", harvest.request(personId, "user"));
    }

    @GetMapping("/api/v1/people/{personId}/harvest")
    List<Map<String, Object>> harvestStatus(@PathVariable UUID personId) {
        require(personId);
        return Rows.camel(jdbc.queryForList("""
                select id, status, priority, requested_at, maw_finished_at, progress::text as progress_json,
                  summary::text as summary_json, error, created_at, updated_at
                from harvest_request where person_id = ? order by created_at desc limit 10""", personId));
    }

    @GetMapping("/api/v1/people/{personId}/metrics")
    List<Map<String, Object>> metrics(@PathVariable UUID personId) {
        require(personId);
        return Rows.camel(jdbc.queryForList("""
                select distinct on (source, metric) source, metric, value, computed, observed_at, source_date
                from metric_observation where person_id = ? order by source, metric, observed_at desc""", personId));
    }

    @GetMapping("/api/v1/people/{personId}/inbox")
    List<InboxService.Candidate> inboxList(@PathVariable UUID personId, @RequestParam(defaultValue = "PENDING") String status) {
        return inbox.list(personId, status);
    }

    @PostMapping("/api/v1/people/{personId}/inbox/{id}/approve")
    Map<String, Object> approve(@PathVariable UUID personId, @PathVariable UUID id, @RequestBody(required = false) ApproveRequest in) {
        return Map.of("publicationId", inbox.approve(personId, id, in == null ? null : in.authorPosition()));
    }

    @PostMapping("/api/v1/people/{personId}/inbox/approve-all")
    Map<String, Object> approveAll(@PathVariable UUID personId) {
        return Map.of("approved", inbox.approveAll(personId));
    }

    @PostMapping("/api/v1/people/{personId}/inbox/{id}/reject")
    void reject(@PathVariable UUID personId, @PathVariable UUID id, @Valid @RequestBody RejectRequest in) {
        inbox.reject(personId, id, in.reason(), in.note());
    }

    @GetMapping("/api/v1/people/{personId}/inbox/rejected")
    List<Map<String, Object>> rejected(@PathVariable UUID personId) {
        return inbox.rejected(personId);
    }

    @DeleteMapping("/api/v1/people/{personId}/inbox/rejected/{rejectedId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void forget(@PathVariable UUID personId, @PathVariable UUID rejectedId) {
        inbox.forgetRejection(personId, rejectedId);
    }

    // ---------------------------------------------------------------- admin

    @GetMapping("/api/v1/admin/maw/health")
    @PreAuthorize("hasPermission('institution', 'ingestion.manage')")
    Map<String, Object> health() {
        return maw.health();
    }

    @PostMapping("/api/v1/admin/maw/register")
    @PreAuthorize("hasPermission('institution', 'ingestion.manage')")
    Map<String, Object> register(@RequestBody RegisterRequest in) {
        List<UUID> ids = in.personIds() != null && !in.personIds().isEmpty() ? in.personIds()
                : jdbc.queryForList("select id from person where status = 'ACTIVE' and deleted_at is null and maw_researcher_id is null",
                UUID.class);
        return harvest.registerBatch(ids);
    }

    @GetMapping("/api/v1/admin/maw/requests")
    @PreAuthorize("hasPermission('institution', 'ingestion.manage')")
    List<Map<String, Object>> requests(@RequestParam(required = false) String status) {
        String sql = """
                select id, person_id, maw_request_id, status, priority, requested_at, process_attempts, error, batch_id,
                  summary::text as summary_json, updated_at from harvest_request %s order by updated_at desc limit 500""";
        return Rows.camel(status == null ? jdbc.queryForList(sql.formatted(""))
                : jdbc.queryForList(sql.formatted("where status = ?"), status));
    }

    @PostMapping("/api/v1/admin/maw/batches/{batchId}/undo")
    @PreAuthorize("hasPermission('institution', 'ingestion.manage')")
    Map<String, Object> undo(@PathVariable UUID batchId, @Valid @RequestBody ReasonRequest in) {
        return Map.of("undone", inbox.undoBatch(batchId, in.reason()));
    }

    @ExceptionHandler(MawClient.Unavailable.class)
    ProblemDetail unavailable(MawClient.Unavailable e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        pd.setTitle(e.getCode());
        pd.setProperty("code", e.getCode());
        return pd;
    }

    @ExceptionHandler(MawClient.MawError.class)
    ProblemDetail mawError(MawClient.MawError e) {
        HttpStatus status = e.status == 409 || e.status == 422 || e.status == 404 ? HttpStatus.UNPROCESSABLE_CONTENT
                : HttpStatus.BAD_GATEWAY;
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, "MAW rejected the request");
        pd.setTitle(e.getCode());
        pd.setProperty("code", e.getCode());
        return pd;
    }

    private void require(UUID personId) {
        if (!peopleAuth.canActFor(personId)) {
            throw new DomainException.Forbidden("forbidden", "Not allowed to act for this person");
        }
    }
}
