package net.rdlultra;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Full application against real PostgreSQL + Valkey containers. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.security.setup-token=test-setup-token",
        "app.security.require-mfa-for-privileged=true",
        // campaign dispatch is driven explicitly by tests (deterministic throttling assertions)
        "app.communication.dispatch-interval=PT1H",
        "app.ops.metrics-token=test-metrics-token",
        // all MockMvc requests share one client address: request budgets are lifted (tests that check them use
        // their own context or distinct remote addresses)
        "app.security.token-budget-per-ip=100000",
        "app.security.setup-attempts-per-ip=100000",
        "app.publicsite.searches-per-minute=100000",
        // T1 (catalogue at setup) is exercised by SetupCatalogueTest in its own context; the shared context keeps the
        // explicit catalogue installs of CatalogInstallTest and friends deterministic
        "app.setup.install-catalog=false",
        // a fresh KVKK erasure ledger per context (the KEK is ephemeral in tests)
        "app.erasure-ledger.dir=${java.io.tmpdir}/rdlultra-erasure-ledger-test/${random.uuid}"
})
public @interface IntegrationTest {
}
