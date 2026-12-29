package com.freshmart.security;

import com.freshmart.common.AppProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.OptionalLong;

/** RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30 s) with +/-1 step tolerance and single-use steps (replay protection). */
@Component
public class TotpService {
    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int STEP_SECONDS = 30;
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final String issuer;

    public TotpService(Clock clock, AppProperties props) {
        this.clock = clock;
        this.issuer = props.security().mfaIssuer();
    }

    public String newSecret() {
        byte[] b = new byte[20];
        random.nextBytes(b);
        return base32(b);
    }

    public String otpAuthUri(String secret, String accountEmail) {
        return "otpauth://totp/" + enc(issuer) + ":" + enc(accountEmail) + "?secret=" + secret
                + "&issuer=" + enc(issuer) + "&algorithm=SHA1&digits=6&period=30";
    }

    /** @return the matched time step if the code is valid and that step is newer than lastUsedStep. */
    public OptionalLong verify(String secret, String code, long lastUsedStep) {
        if (code == null || !code.matches("\\d{6}")) return OptionalLong.empty();
        long now = clock.instant().getEpochSecond() / STEP_SECONDS;
        byte[] key = fromBase32(secret);
        OptionalLong match = OptionalLong.empty();
        for (long step = now - 1; step <= now + 1; step++) {          // evaluate all steps: constant work
            boolean ok = MessageDigest.isEqual(hotp(key, step).getBytes(StandardCharsets.US_ASCII),
                    code.getBytes(StandardCharsets.US_ASCII));
            if (ok && step > lastUsedStep && match.isEmpty()) match = OptionalLong.of(step);
        }
        return match;
    }

    public String codeAt(String secret, long epochSecond) {        // used by tests and nothing else
        return hotp(fromBase32(secret), epochSecond / STEP_SECONDS);
    }

    static String hotp(byte[] key, long counter) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
            int o = h[h.length - 1] & 0x0f;
            int bin = ((h[o] & 0x7f) << 24) | ((h[o + 1] & 0xff) << 16) | ((h[o + 2] & 0xff) << 8) | (h[o + 3] & 0xff);
            return String.format("%06d", bin % 1_000_000);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0, bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) { sb.append(B32.charAt((buffer >> (bits - 5)) & 31)); bits -= 5; }
        }
        if (bits > 0) sb.append(B32.charAt((buffer << (5 - bits)) & 31));
        return sb.toString();
    }

    static byte[] fromBase32(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buffer = 0, bits = 0;
        for (char ch : s.toCharArray()) {
            int v = B32.indexOf(Character.toUpperCase(ch));
            if (v < 0) throw new IllegalArgumentException("bad base32");
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) { out.write((buffer >> (bits - 8)) & 0xff); bits -= 8; }
        }
        return out.toByteArray();
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
}
