package net.rdlultra.ops.internal;

import jakarta.servlet.http.HttpServletRequest;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Panel "Sistem → İçe aktarma (rdl-sis)" (O9, kurulum-yonetimi §11, goc.md §9). Same guard as the rest of the
 * operations API: {@code platform.ops.manage} institution-wide in an MFA-verified session; every action is audited
 * ({@code ops.import.*}). The four-eyes migration request goes through POST /approvals {type: import.migrate}, the
 * rollback through POST /approvals {type: backup.restore} with the pre-migration backup, the report download
 * through GET /jobs/{id}/artifact.
 */
@RestController
@RequestMapping("/api/v1/admin/ops/import")
@PreAuthorize("hasPermission('institution', 'platform.ops.manage')")
class ImportController {

    private final ImportService imports;

    ImportController(ImportService imports) {
        this.imports = imports;
    }

    record CreateInput(ImportService.SourceInput source, ImportService.OptionsInput options, String reason) {
    }

    record SourceUpdate(String kind, String host, Integer port, String database, String username, String password, String tls,
                        String caPem, String reason) {
        ImportService.SourceInput source() {
            return new ImportService.SourceInput(kind, host, port, database, username, password, tls, caPem);
        }

        @Override
        public String toString() {
            return "SourceUpdate[" + source() + "]";
        }
    }

    record ReasonInput(String reason) {
    }

    record CodeMapInput(List<ImportService.DecisionInput> decisions, String reason) {
    }

    record SettingsInput(Boolean smtp, String smtpFrom, ImportService.MawInput maw, String reason) {
    }

    @GetMapping
    Map<String, Object> overview() {
        return imports.overview();
    }

    @PostMapping("/sessions")
    ResponseEntity<Map<String, Object>> create(@RequestBody CreateInput in) {
        return ResponseEntity.status(HttpStatus.CREATED).body(imports.create(in.source(), in.options(), in.reason()));
    }

    @GetMapping("/sessions/{id}")
    Map<String, Object> session(@PathVariable UUID id) {
        return imports.session(id);
    }

    @PutMapping("/sessions/{id}/source")
    Map<String, Object> source(@PathVariable UUID id, @RequestBody SourceUpdate in) {
        return imports.updateSource(id, in.source(), in.reason());
    }

    /**
     * Raw pg_dump upload ({@code application/octet-stream}, Content-Length required, file name in
     * {@code X-File-Name}, URL-encoded); streamed to the agent in chunks, never buffered here.
     */
    @PostMapping(value = "/sessions/{id}/upload", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    Map<String, Object> upload(@PathVariable UUID id, HttpServletRequest request,
                               @RequestHeader(value = "X-File-Name", required = false) String fileName) {
        String name = fileName == null ? null : URLDecoder.decode(fileName, StandardCharsets.UTF_8);
        try {
            return imports.upload(id, request.getInputStream(), request.getContentLengthLong(), name);
        } catch (IOException e) {
            throw new DomainException.Invalid("upload_incomplete", "The upload could not be read");
        }
    }

    @PostMapping("/sessions/{id}/test")
    ResponseEntity<Map<String, Object>> test(@PathVariable UUID id, @RequestBody(required = false) ReasonInput in) {
        return accepted(imports.test(id, in == null ? null : in.reason()));
    }

    @PostMapping("/sessions/{id}/snapshot")
    ResponseEntity<Map<String, Object>> snapshot(@PathVariable UUID id, @RequestBody(required = false) ReasonInput in) {
        return accepted(imports.snapshot(id, in == null ? null : in.reason()));
    }

    @PostMapping("/sessions/{id}/plan")
    ResponseEntity<Map<String, Object>> plan(@PathVariable UUID id, @RequestBody(required = false) ReasonInput in) {
        return accepted(imports.plan(id, in == null ? null : in.reason()));
    }

    @PutMapping("/sessions/{id}/code-map")
    Map<String, Object> codeMap(@PathVariable UUID id, @RequestBody CodeMapInput in) {
        return imports.saveCodeMap(id, in.decisions(), in.reason());
    }

    @GetMapping("/ref-options")
    Map<String, Object> refOptions(@RequestParam String list) {
        return imports.refOptions(list);
    }

    @PostMapping("/sessions/{id}/settings")
    Map<String, Object> settings(@PathVariable UUID id, @RequestBody SettingsInput in) {
        return imports.applySettings(id, Boolean.TRUE.equals(in.smtp()), in.smtpFrom(), in.maw(), in.reason());
    }

    @PostMapping("/sessions/{id}/resume")
    ResponseEntity<Map<String, Object>> resume(@PathVariable UUID id, @RequestBody ReasonInput in) {
        return accepted(imports.resume(id, in.reason()));
    }

    @GetMapping("/sessions/{id}/issues")
    Map<String, Object> issues(@PathVariable UUID id, @RequestParam(required = false) String severity,
                               @RequestParam(required = false) String code, @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "50") int size) {
        return imports.issues(id, severity, code, Math.max(page, 0), Math.clamp(size, 1, 200));
    }

    @GetMapping("/sessions/{id}/report")
    Map<String, Object> report(@PathVariable UUID id) {
        return imports.report(id);
    }

    @PostMapping("/sessions/{id}/close")
    Map<String, Object> close(@PathVariable UUID id, @RequestBody ReasonInput in) {
        return imports.close(id, in.reason());
    }

    private static ResponseEntity<Map<String, Object>> accepted(Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(body);
    }
}
