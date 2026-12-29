package com.freshmart.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.test.context.TestConfiguration;

import java.time.Clock;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTest.ClockConfig.class)
/** Most tests log in as role fixtures without an authenticator, so the "every staff member needs MFA" default is relaxed here; MandatoryMfaIT turns it back on. */
@org.springframework.test.context.TestPropertySource(properties = "app.security.mfa-for-all-staff=false")
public abstract class IntegrationTest {
    public static final String WA_APP_SECRET = "test-app-secret-" + java.util.UUID.randomUUID();     // random per run, never a real secret

    @TestConfiguration
    static class ClockConfig {
        @Bean @Primary MutableClock testClock() { return new MutableClock(); }
        @Bean @Primary FakeWhatsAppClient fakeWhatsAppClient() { return new FakeWhatsAppClient(); }
    }

    @DynamicPropertySource
    static void infra(DynamicPropertyRegistry r) {
        TestInfra.ensureStarted();
        r.add("spring.datasource.url", TestInfra.POSTGRES::getJdbcUrl);
        r.add("spring.datasource.password", () -> TestInfra.APP_PW);
        r.add("spring.flyway.url", TestInfra.POSTGRES::getJdbcUrl);
        r.add("spring.flyway.password", () -> TestInfra.MIGRATOR_PW);
        r.add("spring.data.redis.host", TestInfra.REDIS::getHost);
        r.add("spring.data.redis.port", () -> TestInfra.REDIS.getMappedPort(6379));
        r.add("spring.data.redis.password", () -> TestInfra.REDIS_PW);
        r.add("app.security.encryption-key", () -> TestInfra.ENC_KEY);
        r.add("app.security.hmac-key", () -> TestInfra.HMAC_KEY);
        r.add("app.whatsapp.verify-token", () -> "test-verify-token-not-real");
        r.add("app.whatsapp.app-secret", () -> WA_APP_SECRET);
        r.add("app.whatsapp.access-token", () -> "test-access-token-not-real");
        r.add("app.whatsapp.phone-number-id", () -> "1234567890");
        r.add("app.whatsapp.api-version", () -> "vTEST");
        r.add("app.whatsapp.upi-id", () -> "testshop@upi");
        r.add("app.delivery.shop-lat", () -> "13.0827");                 // test coordinates only (a public landmark), not the real shop
        r.add("app.delivery.shop-lon", () -> "80.2707");
        r.add("app.whatsapp.outbox-job-enabled", () -> "false");       // tests drive the outbox explicitly
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected MutableClock clock;

    @BeforeEach
    void resetClock() { clock.reset(); }
}
