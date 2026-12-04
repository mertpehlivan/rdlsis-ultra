package net.rdlultra.analytics.internal;

import net.rdlultra.shared.security.CurrentUser;
import net.rdlultra.shared.security.UltraPrincipal;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Report centre API (istatistik.md §5). Authorization is decided by the report service and, for every part,
 * by the query engine (scope from the session; the client can only narrow it).
 */
@RestController
class ReportController {

    /** Run request: parameters (unit, yearFrom, yearTo, period, counting, citationSource, set, person, cvFormat, style). */
    record RunRequest(Map<String, Object> params, String format, String locale, Boolean async) {
    }

    record SubscriptionRequest(String reportCode, Map<String, Object> params, String format, String locale, String frequency) {
    }

    private final ReportService reports;

    ReportController(ReportService reports) {
        this.reports = reports;
    }

    private static UltraPrincipal me() {
        return CurrentUser.require();
    }

    @GetMapping("/api/v1/reports")
    List<Map<String, Object>> list(@RequestParam(required = false) String locale) {
        UltraPrincipal p = me();
        return reports.available(p, locale == null ? p.locale() : locale);
    }

    /** 200 with the file when it finished within the synchronous budget; 202 with the job id otherwise. */
    @PostMapping("/api/v1/reports/{code}/run")
    ResponseEntity<?> run(@PathVariable String code, @RequestBody RunRequest r) {
        ReportService.Outcome o = reports.run(me(), code, r.params(), r.format(), r.locale(), Boolean.TRUE.equals(r.async()));
        if (o.file() == null) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("jobId", o.jobId(), "status", "QUEUED",
                    "download", "/api/v1/reports/jobs/" + o.jobId() + "/file"));
        }
        return file(o.file(), o.jobId());
    }

    @GetMapping("/api/v1/reports/jobs")
    List<Map<String, Object>> jobs() {
        return reports.jobs(me().userId());
    }

    @GetMapping("/api/v1/reports/jobs/{id}/file")
    ResponseEntity<byte[]> download(@PathVariable UUID id) {
        return file(reports.download(me().userId(), id), id);
    }

    @GetMapping("/api/v1/reports/subscriptions")
    List<Map<String, Object>> subscriptions() {
        return reports.subscriptions(me().userId());
    }

    @PostMapping("/api/v1/reports/subscriptions")
    Map<String, Object> subscribe(@RequestBody SubscriptionRequest r) {
        return Map.of("id", reports.subscribe(me(), r.reportCode(), r.params(), r.format(), r.locale(), r.frequency()));
    }

    @DeleteMapping("/api/v1/reports/subscriptions/{id}")
    void unsubscribe(@PathVariable UUID id) {
        reports.unsubscribe(me().userId(), id);
    }

    private static ResponseEntity<byte[]> file(ReportService.File f, UUID job) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.filename(), StandardCharsets.UTF_8)
                        .build().toString())
                .header(HttpHeaders.CONTENT_TYPE, f.contentType())
                .header("X-Report-Job", job.toString())
                .cacheControl(CacheControl.noStore())
                .body(f.content());
    }
}
