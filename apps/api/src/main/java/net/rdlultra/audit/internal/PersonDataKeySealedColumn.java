package net.rdlultra.audit.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Per-person data keys (crypto-shredding: a destroyed key is NULL and stays unreadable) (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class PersonDataKeySealedColumn {

    @Bean
    SealedColumn personDataKeyColumn() {
        return new SealedColumn("person_data_key", "person_id", "wrapped_key", "'person-data-key'", "wrapped_key IS NULL");
    }
}
