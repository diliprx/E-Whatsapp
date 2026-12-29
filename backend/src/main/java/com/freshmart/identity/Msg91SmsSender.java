package com.freshmart.identity;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * MSG91 "Send OTP" (POST /api/v5/otp). We generate the code ourselves and pass it as {@code otp}, so verification stays local and the code is only ever stored
 * as a hash. The template (with the ##OTP## variable) must be DLT-approved in MSG91. MSG91 reports many failures with HTTP 200 and {@code "type":"error"} in the
 * body, so the body is checked, not just the status. The auth key goes in a header; neither it, the number nor the code is ever logged.
 */
@Component
public class Msg91SmsSender implements SmsSender {
    private final SmsProperties props;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public Msg91SmsSender(SmsProperties props) { this.props = props; }

    @Override public boolean configured() { return props.providerConfigured(); }

    @Override
    public void sendOtp(String mobile, String otp) throws SmsException {
        if (!configured()) throw new SmsException("sms provider not configured");
        if (!mobile.matches("91[6-9]\\d{9}") || !otp.matches("\\d{4,9}")) throw new SmsException("invalid number or code");
        try {
            URI uri = URI.create(props.apiHost() + "/api/v5/otp?template_id=" + enc(props.templateId()) + "&mobile=" + mobile + "&otp=" + otp);
            if (!"https".equals(uri.getScheme()) && !"localhost".equals(uri.getHost())) throw new SmsException("insecure sms api host");
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("authkey", props.authkey()).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8)).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() / 100 != 2) throw new SmsException("provider HTTP " + res.statusCode());
            var type = json.readTree(res.body()).path("type");
            if (type.isMissingNode() || !"success".equalsIgnoreCase(type.asString())) throw new SmsException("provider rejected the request");
        } catch (SmsException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SmsException("interrupted");
        } catch (Exception e) {
            throw new SmsException("transport error: " + e.getClass().getSimpleName());
        }
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
}
