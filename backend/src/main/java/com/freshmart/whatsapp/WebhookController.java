package com.freshmart.whatsapp;

import com.freshmart.common.Hashing;
import com.freshmart.store.TenantRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Meta's webhook. Unauthenticated at the HTTP layer by design; every POST is authenticated by the HMAC-SHA256 signature of the exact raw body
 * (X-Hub-Signature-256) using the app secret, compared in constant time. Nothing in the payload chooses the tenant.
 */
@RestController
@RequestMapping("/webhooks/whatsapp")
public class WebhookController {
    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);
    private static final int MAX_BODY = 256 * 1024;
    private final WhatsAppProperties props;
    private final InboundService inbound;
    private final TenantRunner tenants;
    private final JsonMapper json = JsonMapper.builder().build();

    public WebhookController(WhatsAppProperties props, InboundService inbound, TenantRunner tenants) { this.props = props; this.inbound = inbound; this.tenants = tenants; }

    /** One-time subscription handshake. */
    @GetMapping(produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> verify(@RequestParam(name = "hub.mode", required = false) String mode, @RequestParam(name = "hub.verify_token", required = false) String token,
                                         @RequestParam(name = "hub.challenge", required = false) String challenge) {
        if (!props.webhookConfigured()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        if (!"subscribe".equals(mode) || token == null || !constantTimeEquals(token, props.verifyToken())) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        if (challenge == null || !challenge.matches("[A-Za-z0-9_-]{1,200}")) return ResponseEntity.badRequest().build();     // never reflect arbitrary input
        return ResponseEntity.ok(challenge);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> receive(@RequestBody byte[] body, @RequestHeader(name = "X-Hub-Signature-256", required = false) String signature) {
        if (!props.webhookConfigured()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        if (body.length > MAX_BODY) return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        if (!validSignature(body, signature)) {
            log.warn("WhatsApp webhook rejected: invalid signature");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        JsonNode root;
        try { root = json.readTree(body); } catch (RuntimeException e) { return ResponseEntity.badRequest().build(); }
        if (!"whatsapp_business_account".equals(text(root.path("object")))) return ResponseEntity.ok().build();

        for (JsonNode entry : root.path("entry"))
            for (JsonNode change : entry.path("changes")) {
                JsonNode value = change.path("value");
                String name = text(value.path("contacts").path(0).path("profile").path("name"));
                for (JsonNode m : value.path("messages")) {
                    String from = text(m.path("from")), id = text(m.path("id")), type = text(m.path("type"));
                    String body0 = switch (type == null ? "" : type) {
                        case "text" -> text(m.path("text").path("body"));
                        case "interactive" -> {                                                     // a tap on a button or list row: only the machine id is used
                            JsonNode i = m.path("interactive");
                            yield text("button_reply".equals(text(i.path("type"))) ? i.path("button_reply").path("id") : i.path("list_reply").path("id"));
                        }
                        case "location" -> locationText(m.path("location"));
                        default -> null;
                    };
                    tenants.callInDefaultStore(() -> { inbound.message(from, name, id, type, body0); return null; });
                }
                for (JsonNode s : value.path("statuses")) {
                    String id = text(s.path("id")), st = text(s.path("status"));
                    if (id != null && st != null) tenants.callInDefaultStore(() -> { inbound.status(id, st.toUpperCase(java.util.Locale.ROOT)); return null; });
                }
            }
        return ResponseEntity.ok().build();
    }

    boolean validSignature(byte[] body, String header) {
        if (header == null || !header.startsWith("sha256=")) return false;
        String expected = Hashing.hmacSha256Hex(props.appSecret().getBytes(StandardCharsets.UTF_8), body);
        return constantTimeEquals(header.substring(7).toLowerCase(java.util.Locale.ROOT), expected);
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** "lat,lon" from a shared pin, or null if either coordinate is missing or not a number. Name/address labels sent with the pin are ignored: they are free text from the customer. */
    private static String locationText(JsonNode loc) {
        JsonNode la = loc.path("latitude"), lo = loc.path("longitude");
        if (!la.isNumber() || !lo.isNumber()) return null;
        return la.asDouble() + "," + lo.asDouble();
    }

    private static String text(JsonNode n) { return n == null || n.isMissingNode() || n.isNull() ? null : n.asString(); }
}
