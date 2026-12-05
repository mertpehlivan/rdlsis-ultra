package net.rdlultra.support.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Tracking tokens of support tickets (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class TrackingTokenSealedColumn {

    @Bean
    SealedColumn trackingTokenColumn() {
        return new SealedColumn("support_ticket", "id", "tracking_token_sealed", "'support-tracking-token'", null);
    }
}
