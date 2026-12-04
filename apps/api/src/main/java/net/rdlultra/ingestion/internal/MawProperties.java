package net.rdlultra.ingestion.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * MAW settings (env names kept from rdl-sis for operators: MAW_BASE_URL, MAW_API_KEY, …).
 *
 * @param ratePerMinute    shared token budget for all replicas (MAW limit is 120/min per key)
 * @param userShare        fraction of the budget background lanes may not consume (reserved for user requests)
 * @param assessorMode     off (all to inbox) | shadow (decide but do not apply) | on
 * @param autoApplyDailyCap max researchers per day whose works are auto-applied
 * @param harvestBatch     researchers per scheduled harvest run (harvest cadence ≠ pull cadence)
 */
@ConfigurationProperties("app.maw")
record MawProperties(String baseUrl, String apiKey, Duration pollInterval, double minIntervalHours, int ratePerMinute,
                     double userShare, String assessorMode, int autoApplyDailyCap, int harvestBatch,
                     int newWorksReviewThreshold, Duration connectTimeout, Duration readTimeout) {

    MawProperties {
        pollInterval = pollInterval == null ? Duration.ofSeconds(45) : pollInterval;
        ratePerMinute = ratePerMinute <= 0 ? 100 : ratePerMinute;
        userShare = userShare <= 0 ? 0.2 : userShare;
        assessorMode = assessorMode == null ? "shadow" : assessorMode;
        autoApplyDailyCap = autoApplyDailyCap <= 0 ? 300 : autoApplyDailyCap;
        harvestBatch = harvestBatch <= 0 ? 50 : harvestBatch;
        newWorksReviewThreshold = newWorksReviewThreshold <= 0 ? 30 : newWorksReviewThreshold;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(30) : readTimeout;
    }

    boolean configured() {
        return baseUrl != null && !baseUrl.isBlank() && apiKey != null && !apiKey.isBlank();
    }
}
