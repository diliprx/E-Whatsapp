package com.freshmart.whatsapp;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Talks to the WhatsApp Cloud API over HTTPS with a bearer token from the environment. Never logs the token, the recipient or the message. */
@Component
public class HttpWhatsAppClient implements WhatsAppClient {
    private final WhatsAppProperties props;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public HttpWhatsAppClient(WhatsAppProperties props) { this.props = props; }

    @Override public boolean configured() { return props.sendingConfigured(); }

    @Override
    public String sendText(String to, String text) throws SendException {
        Map<String, Object> body = envelope(to);
        body.put("type", "text");
        body.put("text", Map.of("preview_url", false, "body", text));
        return post(body);
    }

    @Override
    @SuppressWarnings("unchecked")
    public String sendInteractive(String to, String interactiveJson) throws SendException {
        Map<String, Object> body = envelope(to);
        body.put("type", "interactive");
        try { body.put("interactive", json.readValue(interactiveJson, Map.class)); }
        catch (RuntimeException e) { throw new SendException("malformed interactive message", false); }
        return post(body);
    }

    private static Map<String, Object> envelope(String to) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("messaging_product", "whatsapp");
        body.put("recipient_type", "individual");
        body.put("to", to);
        return body;
    }

    private String post(Map<String, Object> body) throws SendException {
        if (!configured()) throw new SendException("not configured", true);
        try {
            URI uri = URI.create(props.apiHost() + "/" + props.apiVersion() + "/" + props.phoneNumberId() + "/messages");
            if (!"https".equals(uri.getScheme()) && !"localhost".equals(uri.getHost())) throw new SendException("insecure api host", false);
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + props.accessToken()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = res.statusCode();
            if (code / 100 == 2) {
                var id = json.readTree(res.body()).path("messages").path(0).path("id");
                if (id.isMissingNode() || id.isNull()) throw new SendException("no message id in response", true);
                return id.asString();
            }
            throw new SendException("HTTP " + code, code == 429 || code >= 500);      // 4xx (bad number, policy, expired token) is permanent; never retry blindly
        } catch (SendException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SendException("interrupted", true);
        } catch (Exception e) {
            throw new SendException("transport error: " + e.getClass().getSimpleName(), true);
        }
    }
}
