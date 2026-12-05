package net.rdlultra.platform.internal;

import net.rdlultra.shared.crypto.SealedColumn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** SMTP password / MAW key of the application settings, sealed per section (O6 KEK rotation: re-sealed and counted by the ops module). */
@Configuration(proxyBeanMethods = false)
class AppSettingSealedColumn {

    @Bean
    SealedColumn appSettingColumn() {
        return new SealedColumn("app_setting", "section", "secret", "'app-setting-' || section", null);
    }
}
