package net.rdlultra.ops.internal;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.util.Map;

/**
 * One-time backup download (kurulum-yonetimi §7, O4): the link issued by POST backups/{id}/download-link, used once
 * within 15 minutes by the operator it was issued to. The agent streams a tar of exactly the files of the verified
 * backup's manifest — still encrypted; no other file of the backup disk is reachable. Audited.
 */
@RestController
@PreAuthorize("hasPermission('institution', 'platform.ops.manage')")
class OpsDownloadController {

    private final BackupOpsService backupOps;
    private final AgentClient agent;
    private final OpsService ops;

    OpsDownloadController(BackupOpsService backupOps, AgentClient agent, OpsService ops) {
        this.backupOps = backupOps;
        this.agent = agent;
        this.ops = ops;
    }

    @GetMapping("/api/v1/ops-download/{token}")
    void download(@PathVariable String token, HttpServletResponse res) throws IOException {
        ops.requireAgent();
        String backup = backupOps.consumeLink(token);
        HttpResponse<InputStream> up = agent.open("/v1/backups/" + AgentClient.segment(backup) + "/archive", Map.of(),
                "application/x-tar", null);
        long sent = 0;
        boolean complete = false;
        try (InputStream in = up.body(); OutputStream out = res.getOutputStream()) {
            res.setStatus(200);
            res.setContentType("application/x-tar");
            res.setHeader("Content-Disposition", "attachment; filename=\"rdlultra-backup-" + backup + ".tar\"");
            res.setHeader("Cache-Control", "no-store");
            long length = up.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (length >= 0) {
                res.setContentLengthLong(length);
            }
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                sent += n;
            }
            complete = length < 0 || sent == length;
        } finally {
            backupOps.auditDownload(backup, sent, complete);
        }
    }
}
