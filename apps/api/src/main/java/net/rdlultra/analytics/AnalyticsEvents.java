package net.rdlultra.analytics;

import java.util.UUID;

/** Events of the analytics module (consumed by the notification centre). */
public final class AnalyticsEvents {

    private AnalyticsEvents() {
    }

    /** A report generated in the background is ready for download by {@code userId}. */
    public record ReportReady(UUID userId, UUID jobId, String reportCode, String reportTitle, int validDays) {
    }
}
