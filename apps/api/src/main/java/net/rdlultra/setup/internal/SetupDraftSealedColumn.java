package net.rdlultra.setup.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Secrets of the setup wizard draft (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class SetupDraftSealedColumn {

    @Bean
    SealedColumn setupDraftColumn() {
        return new SealedColumn("setup_draft", "id", "secrets", "'setup-draft'", null);
    }
}
