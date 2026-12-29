package com.freshmart.identity;

import com.freshmart.audit.SecurityEventService;
import com.freshmart.common.ApiException;
import com.freshmart.common.AppProperties;
import com.freshmart.common.Hashing;
import com.freshmart.security.FieldCipher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff one-time codes by SMS. The code is random (SecureRandom), valid for a few minutes, usable once, limited in wrong guesses, stored only as a keyed hash,
 * and sending is rate-limited per user and per day (cost and abuse control). A new code cancels the previous one.
 */
@Service
public class SmsOtpService {
    public record Sent(String phoneHint, int resendInSeconds) {}

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private final SmsProperties props;
    private final SmsSender sender;
    private final JdbcClient jdbc;
    private final FieldCipher cipher;
    private final SecurityEventService events;
    private final Clock clock;
    private final byte[] hmacKey;
    private final SecureRandom random = new SecureRandom();

    public SmsOtpService(SmsProperties props, SmsSender sender, JdbcClient jdbc, FieldCipher cipher, SecurityEventService events, AppProperties app, Clock clock) {
        this.props = props; this.sender = sender; this.jdbc = jdbc; this.cipher = cipher; this.events = events; this.clock = clock;
        this.hmacKey = Base64.getDecoder().decode(app.security().hmacKey().trim());
        if (props.enabled() && !sender.configured())
            throw new IllegalStateException("app.sms.enabled=true but the SMS provider is not configured (SMS_MSG91_AUTHKEY / SMS_MSG91_TEMPLATE_ID)");
    }

    public boolean enabled() { return props.enabled(); }

    /** Accepts 9876543210, 09876543210, 919876543210, +91 98765 43210. @return the 10-digit national number. */
    public static String normalizePhone(String raw) {
        if (raw == null) throw ApiException.badRequest("INVALID_PHONE", "Enter a valid Indian mobile number");
        String d = raw.replaceAll("[\\s\\-()]", "");
        if (d.startsWith("+")) d = d.substring(1);
        if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        else if (d.length() == 11 && d.startsWith("0")) d = d.substring(1);
        if (!d.matches("[6-9]\\d{9}")) throw ApiException.badRequest("INVALID_PHONE", "Enter a valid Indian mobile number");
        return d;
    }

    public String encryptPhone(UUID userId, String raw) { return cipher.encrypt(normalizePhone(raw), "user.phone:" + userId); }

    /** "+91 ••••• 51959": enough for the user to recognise their phone, not enough to disclose it. */
    public static String hint(String tenDigits) { return "+91 \u2022\u2022\u2022\u2022\u2022 " + tenDigits.substring(5); }

    /** Masked phone for staff screens, or null if none is registered. */
    public String hintOf(UserAccount user) { return phoneOf(user).map(SmsOtpService::hint).orElse(null); }

    @Transactional(noRollbackFor = ApiException.class)
    public Sent send(UserAccount user) {
        if (!props.enabled()) throw ApiException.conflict("SMS_NOT_ENABLED", "SMS codes are not enabled");
        String phone = phoneOf(user).orElseThrow(() -> ApiException.forbidden("PHONE_REQUIRED", "No phone number is registered for this account. Ask the owner to add one."));
        Instant now = clock.instant();

        var latest = jdbc.sql("SELECT created_at, expires_at, consumed_at FROM sms_otps WHERE store_id=:s AND user_id=:u ORDER BY created_at DESC LIMIT 1")
                .param("s", user.getStoreId()).param("u", user.getId())
                .query((rs, i) -> new Instant[]{rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toInstant(), rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()}).optional();
        if (latest.isPresent() && latest.get()[2] == null && latest.get()[1].isAfter(now)) {          // a live code was sent a moment ago: do not send (and pay for) another
            long wait = Duration.between(now, latest.get()[0].plus(props.resendCooldown())).toSeconds();
            if (wait > 0) return new Sent(hint(phone), (int) wait);
        }
        long lastHour = count("created_at > :since AND user_id=:u", user, Timestamp.from(now.minus(Duration.ofHours(1))));
        if (lastHour >= props.maxPerUserPerHour()) {
            events.record("SMS_OTP_RATE_LIMITED", "WARNING", user.getId(), null, Map.of());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SMS_LIMIT", "Too many codes requested. Please try again later.");
        }
        Instant dayStart = now.atZone(IST).toLocalDate().atStartOfDay(IST).toInstant();
        if (count("created_at >= :since", user, Timestamp.from(dayStart)) >= props.maxPerStorePerDay()) {
            events.record("SMS_DAILY_CAP_REACHED", "HIGH", user.getId(), null, Map.of());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SMS_LIMIT", "The daily SMS limit was reached. Ask the owner.");
        }

        String code = String.format("%06d", random.nextInt(1_000_000));
        UUID id = UUID.randomUUID();
        jdbc.sql("UPDATE sms_otps SET consumed_at=:now WHERE store_id=:s AND user_id=:u AND consumed_at IS NULL")
                .param("now", Timestamp.from(now)).param("s", user.getStoreId()).param("u", user.getId()).update();
        jdbc.sql("INSERT INTO sms_otps(id, store_id, user_id, code_hash, created_at, expires_at) VALUES (:id,:s,:u,:h,:c,:e)")
                .param("id", id).param("s", user.getStoreId()).param("u", user.getId()).param("h", hash(id, code))
                .param("c", Timestamp.from(now)).param("e", Timestamp.from(now.plus(props.otpTtl()))).update();
        try {
            sender.sendOtp("91" + phone, code);
        } catch (SmsSender.SmsException e) {
            jdbc.sql("UPDATE sms_otps SET consumed_at=:now WHERE id=:id").param("now", Timestamp.from(now)).param("id", id).update();      // an unsent code must not stay usable
            events.record("SMS_OTP_SEND_FAILED", "WARNING", user.getId(), null, Map.of("reason", e.getMessage()));
            throw new ApiException(HttpStatus.BAD_GATEWAY, "SMS_SEND_FAILED", "Could not send the code. Please try again in a moment.");
        }
        return new Sent(hint(phone), (int) props.resendCooldown().toSeconds());
    }

    /** @return true exactly once per sent code. Wrong guesses are counted (and persist); too many wrongs burn the code. */
    @Transactional(noRollbackFor = ApiException.class)
    public boolean verify(UserAccount user, String code) {
        if (code == null || !code.matches("\\d{6}")) return false;
        Instant now = clock.instant();
        var row = jdbc.sql("SELECT id, code_hash, attempts FROM sms_otps WHERE store_id=:s AND user_id=:u AND consumed_at IS NULL AND expires_at > :now ORDER BY created_at DESC LIMIT 1 FOR UPDATE")
                .param("s", user.getStoreId()).param("u", user.getId()).param("now", Timestamp.from(now))
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getBytes(2), rs.getInt(3)}).optional();
        if (row.isEmpty()) return false;
        UUID id = (UUID) row.get()[0];
        int attempts = (int) row.get()[2];
        if (attempts >= props.maxAttempts()) return false;
        jdbc.sql("UPDATE sms_otps SET attempts = attempts + 1 WHERE id=:id").param("id", id).update();
        if (!MessageDigest.isEqual((byte[]) row.get()[1], hash(id, code))) {
            if (attempts + 1 >= props.maxAttempts()) jdbc.sql("UPDATE sms_otps SET consumed_at=:now WHERE id=:id AND consumed_at IS NULL").param("now", Timestamp.from(now)).param("id", id).update();
            return false;
        }
        return jdbc.sql("UPDATE sms_otps SET consumed_at=:now WHERE id=:id AND consumed_at IS NULL").param("now", Timestamp.from(now)).param("id", id).update() == 1;
    }

    private Optional<String> phoneOf(UserAccount user) {
        return user.getPhoneEnc() == null ? Optional.empty() : Optional.of(cipher.decrypt(user.getPhoneEnc(), "user.phone:" + user.getId()));
    }

    private long count(String where, UserAccount user, Timestamp since) {
        var spec = jdbc.sql("SELECT count(*) FROM sms_otps WHERE store_id=:s AND " + where).param("s", user.getStoreId()).param("since", since);
        if (where.contains(":u")) spec = spec.param("u", user.getId());
        return spec.query(Long.class).single();
    }

    private byte[] hash(UUID id, String code) { return Hashing.hmacSha256(hmacKey, "smsotp:" + id + ":" + code); }
}
