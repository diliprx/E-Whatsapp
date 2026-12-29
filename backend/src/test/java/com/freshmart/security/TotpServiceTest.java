package com.freshmart.security;

import com.freshmart.common.AppProperties;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class TotpServiceTest {
    // RFC 6238 Appendix B test secret "12345678901234567890" (SHA-1). 6-digit values are the last 6 of the 8-digit vectors.
    private static final String SECRET = TotpService.base32("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    private TotpService at(long epochSecond) {
        var props = new AppProperties(null, new AppProperties.Security("k", "h", true, null, null, 5, null, 30, null, "FreshMart", true), null, null, null);
        return new TotpService(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC), props);
    }

    @Test void matchesRfc6238Vectors() {
        assertThat(at(59).codeAt(SECRET, 59)).isEqualTo("287082");
        assertThat(at(1111111109).codeAt(SECRET, 1111111109)).isEqualTo("081804");
        assertThat(at(1234567890).codeAt(SECRET, 1234567890)).isEqualTo("005924");
        assertThat(at(20000000000L).codeAt(SECRET, 20000000000L)).isEqualTo("353130");
    }
    @Test void acceptsAdjacentStepOnlyOnce() {
        TotpService t = at(1_000_000_000L);
        String code = t.codeAt(SECRET, 1_000_000_000L - 30);                 // previous step: inside tolerance
        var step = t.verify(SECRET, code, 0);
        assertThat(step).isPresent();
        assertThat(t.verify(SECRET, code, step.getAsLong())).isEmpty();       // replay rejected
    }
    @Test void rejectsOutOfWindowAndMalformed() {
        TotpService t = at(1_000_000_000L);
        assertThat(t.verify(SECRET, t.codeAt(SECRET, 1_000_000_000L - 120), 0)).isEmpty();
        assertThat(t.verify(SECRET, "12345", 0)).isEmpty();
        assertThat(t.verify(SECRET, "abcdef", 0)).isEmpty();
        assertThat(t.verify(SECRET, null, 0)).isEmpty();
    }
    @Test void generatedSecretsAreRandomBase32() {
        TotpService t = at(0);
        assertThat(t.newSecret()).matches("[A-Z2-7]{32}").isNotEqualTo(t.newSecret());
        assertThat(t.otpAuthUri("ABC", "a@b.in")).startsWith("otpauth://totp/FreshMart:a%40b.in?secret=ABC");
    }
}
