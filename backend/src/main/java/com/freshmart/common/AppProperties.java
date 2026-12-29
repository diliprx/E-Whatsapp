package com.freshmart.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

@Validated
@ConfigurationProperties("app")
public record AppProperties(Store store, Security security, Cors cors, Bootstrap bootstrap, Openapi openapi) {

    public record Store(String slug) {}

    public record Security(
            String encryptionKey,
            String hmacKey,
            @DefaultValue("true") boolean cookieSecure,
            @DefaultValue("30m") Duration sessionIdleTimeout,
            @DefaultValue("12h") Duration sessionAbsoluteTimeout,
            @DefaultValue("5") int loginMaxFailures,
            @DefaultValue("15m") Duration loginFailureWindow,
            @DefaultValue("30") int ipRequestsPerMinute,
            @DefaultValue("10m") Duration mfaRecentWindow,
            @DefaultValue("FreshMart") String mfaIssuer) {}

    public record Cors(@DefaultValue List<String> allowedOrigins) {}

    public record Bootstrap(String ownerEmail, String ownerPassword, String ownerPhone) {}

    public record Openapi(@DefaultValue("false") boolean enabled) {}
}
