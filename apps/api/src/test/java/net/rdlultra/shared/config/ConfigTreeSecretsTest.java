package net.rdlultra.shared.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Production secrets come from a Spring config tree (infra/compose.prod.yaml: one file per property under
 * /run/secrets/ultra/). The prod profile binds DB_PASSWORD, APP_KEK_BASE64, APP_SETUP_TOKEN, spring.data.redis.password
 * and ULTRA_AGENT_HMAC_KEY from it; also checks L8 (no OpenAPI in prod) and L9 (no profile → fail fast).
 */
class ConfigTreeSecretsTest {

    @Configuration(proxyBeanMethods = false)
    static class Empty {
    }

    @Test
    void prodProfileBindsTheConfigTreeSecrets(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("DB_PASSWORD"), "db-secret\n");
        Files.writeString(dir.resolve("APP_KEK_BASE64"), "a2VrLWJhc2U2NC12YWx1ZS0wMTIzNDU2Nzg5YWJjZGVm\n");
        Files.writeString(dir.resolve("APP_SETUP_TOKEN"), "setup-secret\n");
        Files.writeString(dir.resolve("spring.data.redis.password"), "valkey-secret\n");
        Files.writeString(dir.resolve("ULTRA_AGENT_HMAC_KEY"), "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=\n");
        Files.writeString(dir.resolve("PUBLIC_INTERNAL_TOKEN"), "web-internal-secret\n");
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(Empty.class)
                .web(WebApplicationType.NONE).logStartupInfo(false)
                .profiles("prod")
                .run("--spring.config.import=optional:configtree:" + dir.toAbsolutePath().toString().replace('\\', '/') + "/",
                        "--logging.structured.format.console=")) {
            Environment env = ctx.getEnvironment();
            assertThat(env.getProperty("spring.datasource.password")).isEqualTo("db-secret");
            assertThat(env.getProperty("app.security.kek-base64")).isEqualTo("a2VrLWJhc2U2NC12YWx1ZS0wMTIzNDU2Nzg5YWJjZGVm");
            assertThat(env.getProperty("app.security.setup-token")).isEqualTo("setup-secret");
            assertThat(env.getProperty("spring.data.redis.password")).isEqualTo("valkey-secret");
            assertThat(env.getProperty("app.ops.agent.hmac-key")).isEqualTo("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=");
            // the web server's shared secret for the client-address hint on /api/v1/public/** (search budget)
            assertThat(env.getProperty("app.public.internal-token")).isEqualTo("web-internal-secret");
            // L8: no public OpenAPI description in production; forwarded headers only from internal proxies
            assertThat(env.getProperty("springdoc.api-docs.enabled")).isEqualTo("false");
            assertThat(env.getProperty("server.forward-headers-strategy")).isEqualTo("native");
        }
    }

    @Test
    void startingWithoutAProfileFailsFast() {
        assertThatThrownBy(() -> new ProfileGuard(new MockEnvironment())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SPRING_PROFILES_ACTIVE");
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        new ProfileGuard(dev);
    }
}
