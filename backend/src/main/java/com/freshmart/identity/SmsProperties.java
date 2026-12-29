package com.freshmart.identity;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * SMS one-time codes for staff sign-in. Off by default (the authenticator-app second factor then applies). When enabled, every staff login needs a code sent to the
 * phone number the owner registered. The MSG91 auth key and template id come from the environment only.
 */
@ConfigurationProperties("app.sms")
public record SmsProperties(@DefaultValue("false") boolean enabled,
                            String authkey, String templateId,
                            @DefaultValue("https://control.msg91.com") String apiHost,
                            @DefaultValue("5m") Duration otpTtl,
                            @DefaultValue("30s") Duration resendCooldown,
                            @DefaultValue("5") int maxAttempts,
                            @DefaultValue("6") int maxPerUserPerHour,
                            @DefaultValue("200") int maxPerStorePerDay) {
    static boolean has(String s) { return s != null && !s.isBlank(); }
    public boolean providerConfigured() { return has(authkey) && has(templateId); }
}
