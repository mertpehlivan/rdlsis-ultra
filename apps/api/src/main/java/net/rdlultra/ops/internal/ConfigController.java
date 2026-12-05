package net.rdlultra.ops.internal;

import net.rdlultra.platform.AppSettingsAdmin;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Sistem → Yapılandırma (agent-protocol §9.7): infrastructure settings (versions, preview, apply, history, settings
 * package) and application settings (saved at once, SMTP / MAW tests). {@code platform.ops.manage} in an MFA-verified
 * session, as the rest of the Sistem section.
 */
@RestController
@RequestMapping("/api/v1/admin/ops")
@PreAuthorize("hasPermission('institution', 'platform.ops.manage')")
class ConfigController {

    private final ConfigOpsService config;
    private final AppSettingsOps app;

    ConfigController(ConfigOpsService config, AppSettingsOps app) {
        this.config = config;
        this.app = app;
    }

    record PreviewInput(Map<String, Object> settings) {
    }

    record ApplyInput(Map<String, Object> settings, String expectSha256, String reason, Integer revertOf) {
    }

    record MailSave(String host, Integer port, String security, String username, String password, String from,
                    String reason) {
        AppSettingsAdmin.MailInput input() {
            return new AppSettingsAdmin.MailInput(host, port, security, username, password, from);
        }

        @Override
        public String toString() {
            return input() + "[reason=" + reason + "]";
        }
    }

    record MawSave(String baseUrl, String apiKey, String reason) {
        AppSettingsAdmin.MawInput input() {
            return new AppSettingsAdmin.MawInput(baseUrl, apiKey);
        }

        @Override
        public String toString() {
            return input() + "[reason=" + reason + "]";
        }
    }

    record GeneralSave(String publicBaseUrl, Integer sessionIdleMinutes, String mfaPolicy, String reason) {
    }

    // ------------------------------------------------------------------ infrastructure settings

    @GetMapping("/config")
    Map<String, Object> overview() {
        return config.overview();
    }

    @PostMapping("/config/preview")
    Map<String, Object> preview(@RequestBody(required = false) PreviewInput in) {
        return config.preview(in == null ? null : in.settings());
    }

    @PostMapping("/config/apply")
    ResponseEntity<Map<String, Object>> apply(@RequestBody(required = false) ApplyInput in) {
        ApplyInput a = in == null ? new ApplyInput(null, null, null, null) : in;
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(config.apply(a.settings(), a.expectSha256(), a.reason(), a.revertOf()));
    }

    @GetMapping("/config/history")
    Map<String, Object> history(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return config.history(page, size);
    }

    @GetMapping("/config/history/{version}")
    Map<String, Object> version(@PathVariable int version) {
        return config.version(version);
    }

    @GetMapping("/config/export")
    ResponseEntity<Map<String, Object>> export() {
        Map<String, Object> pack = config.export();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(config.exportFilename(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(pack);
    }

    @PostMapping("/config/import")
    Map<String, Object> analyseImport(@RequestBody(required = false) Map<String, Object> pack) {
        return config.analyseImport(pack);
    }

    // ------------------------------------------------------------------ application settings

    @GetMapping("/settings/app")
    Map<String, Object> appSettings() {
        return app.view();
    }

    @PutMapping("/settings/app/mail")
    Map<String, Object> saveMail(@RequestBody(required = false) MailSave in) {
        return app.saveMail(in == null ? null : in.input(), in == null ? null : in.reason());
    }

    @PostMapping("/settings/app/mail/test")
    Map<String, Object> testMail(@RequestBody(required = false) AppSettingsOps.MailTest in) {
        return app.testMail(in);
    }

    @PutMapping("/settings/app/maw")
    Map<String, Object> saveMaw(@RequestBody(required = false) MawSave in) {
        return app.saveMaw(in == null ? null : in.input(), in == null ? null : in.reason());
    }

    @PostMapping("/settings/app/maw/test")
    Map<String, Object> testMaw(@RequestBody(required = false) AppSettingsOps.MawTest in) {
        return app.testMaw(in);
    }

    @PutMapping("/settings/app/general")
    Map<String, Object> saveGeneral(@RequestBody(required = false) GeneralSave in) {
        return app.saveGeneral(in == null ? null
                        : new AppSettingsAdmin.GeneralInput(in.publicBaseUrl(), in.sessionIdleMinutes(), in.mfaPolicy()),
                in == null ? null : in.reason());
    }

    @GetMapping("/settings/app/history")
    Map<String, Object> appHistory(@RequestParam(required = false) String section) {
        return app.history(section);
    }
}
