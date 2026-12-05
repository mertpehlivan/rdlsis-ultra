package net.rdlultra.identity.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** TOTP secrets of the accounts (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class MfaSecretSealedColumn {

    @Bean
    SealedColumn mfaSecretColumn() {
        return new SealedColumn("user_account", "id", "mfa_secret_sealed", "'mfa-secret'", null);
    }
}
