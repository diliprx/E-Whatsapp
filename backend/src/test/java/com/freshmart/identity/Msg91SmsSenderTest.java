package com.freshmart.identity;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Talks to a local stand-in for MSG91 (never the real service) to pin down the exact request and the way failures are read. */
class Msg91SmsSenderTest {
    record Seen(String method, String path, String query, String authkey, String body) {}

    HttpServer server;
    final AtomicReference<Seen> seen = new AtomicReference<>();
    volatile int status = 200;
    volatile String reply = "{\"message\":\"abc123\",\"type\":\"success\"}";

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            seen.set(new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getRawQuery(), ex.getRequestHeaders().getFirst("authkey"),
                    new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private Msg91SmsSender sender(String authkey, String template) {
        return new Msg91SmsSender(new SmsProperties(true, authkey, template, "http://localhost:" + server.getAddress().getPort(), Duration.ofMinutes(5), Duration.ofSeconds(30), 5, 6, 200));
    }

    @Test void sendsTheDocumentedRequestWithTheKeyInAHeaderOnly() throws Exception {
        sender("test-authkey-not-real", "tmpl123").sendOtp("919876543210", "042917");
        var s = seen.get();
        assertThat(s.method()).isEqualTo("POST");
        assertThat(s.path()).isEqualTo("/api/v5/otp");
        assertThat(s.query()).contains("template_id=tmpl123").contains("mobile=919876543210").contains("otp=042917").doesNotContain("authkey");
        assertThat(s.authkey()).isEqualTo("test-authkey-not-real");
    }

    @Test void aSuccessStatusWithAnErrorBodyIsAFailure() {
        reply = "{\"message\":\"The provided flow ID or template ID is invalid.\",\"type\":\"error\"}";      // MSG91 answers many errors with HTTP 200
        assertThatThrownBy(() -> sender("k", "bad").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class).hasMessageNotContaining("123456").hasMessageNotContaining("9198765");
    }

    @Test void httpErrorsAndGarbageAreFailures() {
        status = 401; reply = "{\"message\":\"Auth Key missing\",\"type\":\"error\"}";
        assertThatThrownBy(() -> sender("k", "t").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);
        status = 200; reply = "not json";
        assertThatThrownBy(() -> sender("k", "t").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);
        status = 200; reply = "{}";
        assertThatThrownBy(() -> sender("k", "t").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);
    }

    @Test void badInputsAndMissingConfigurationNeverReachTheNetwork() {
        assertThatThrownBy(() -> sender("k", "t").sendOtp("9876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);          // no country code
        assertThatThrownBy(() -> sender("k", "t").sendOtp("919876543210", "12ab56")).isInstanceOf(SmsSender.SmsException.class);
        assertThatThrownBy(() -> sender("", "t").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);
        assertThatThrownBy(() -> sender("k", "").sendOtp("919876543210", "123456")).isInstanceOf(SmsSender.SmsException.class);
        assertThat(seen.get()).isNull();
    }

    @Test void phoneNumbersAreNormalisedAndMasked() {
        assertThat(SmsOtpService.normalizePhone("+91 73588 51959")).isEqualTo("7358851959");
        assertThat(SmsOtpService.normalizePhone("07358851959")).isEqualTo("7358851959");
        assertThat(SmsOtpService.normalizePhone("917358851959")).isEqualTo("7358851959");
        assertThat(SmsOtpService.hint("7358851959")).endsWith("51959").doesNotContain("73588");
        for (String bad : new String[]{"12345", "5358851959", "73588519590", "abcdefghij", "", null})
            assertThatThrownBy(() -> SmsOtpService.normalizePhone(bad)).hasMessageContaining("valid Indian mobile");
    }
}
