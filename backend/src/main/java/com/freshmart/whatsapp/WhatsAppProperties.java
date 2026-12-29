package com.freshmart.whatsapp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** All secrets arrive from the environment. Blank values mean "not configured": the webhook refuses traffic and nothing is sent. */
@ConfigurationProperties("app.whatsapp")
public record WhatsAppProperties(String verifyToken, String appSecret, String accessToken, String phoneNumberId, String apiVersion, String upiId,
                                 @DefaultValue("https://graph.facebook.com") String apiHost,
                                 @DefaultValue("30") int messagesPerMinute,
                                 @DefaultValue("3") int maxOpenUnpaidOrders,
                                 @DefaultValue("5") int maxSendAttempts) {
    private static boolean has(String s) { return s != null && !s.isBlank(); }
    public boolean webhookConfigured() { return has(appSecret) && has(verifyToken); }
    public boolean sendingConfigured() { return has(accessToken) && has(phoneNumberId) && has(apiVersion); }
}
