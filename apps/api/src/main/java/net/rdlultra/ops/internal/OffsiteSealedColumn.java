package net.rdlultra.ops.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Offsite backup target credentials (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class OffsiteSealedColumn {

    @Bean
    SealedColumn offsiteColumn() {
        return new SealedColumn("ops_backup_settings", "id", "offsite_secret", "'ops-offsite'", null);
    }

    /** Passphrase of a pending migration.export request (O7); short-lived, re-sealed like any other column. */
    @Bean
    SealedColumn opsJobSecretColumn() {
        return new SealedColumn("ops_job", "id", "secret_sealed", "'ops-job-secret'", null);
    }

    /** Session key and rdl-sis password of an open import session (O9); wiped when the session is closed. */
    @Bean
    SealedColumn importSessionSecretColumn() {
        return new SealedColumn("ops_import_session", "id", "secret_sealed", "'" + ImportJobs.PURPOSE + "'", null);
    }
}
