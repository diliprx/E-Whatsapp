package com.freshmart.whatsapp;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Staff inbox: take over a chat from the bot, reply as a person, hand it back. Every action is audited (message text is never written to the audit log). */
@RestController
@RequestMapping("/api/v1/admin/conversations")
@PreAuthorize("hasAuthority('CUSTOMER_SUPPORT_HANDLE')")
public class ConversationController {
    public record ReplyRequest(@NotBlank @Size(max = 1000) String text) {}
    private final ConversationService store;
    private final AuditService audit;
    private final Clock clock;

    public ConversationController(ConversationService store, AuditService audit, Clock clock) { this.store = store; this.audit = audit; this.clock = clock; }

    @GetMapping
    public List<ConversationService.ConvSummary> list(@RequestParam(required = false) String handover, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        if (handover != null && !handover.equals("HUMAN") && !handover.equals("BOT")) throw ApiException.badRequest("INVALID_FILTER", "handover must be HUMAN or BOT");
        return store.list(handover, page, size);
    }

    @GetMapping("/{id}/messages")
    public List<ConversationService.MessageView> messages(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        audit.record(p.userId(), p.email(), "CONVERSATION_VIEWED", "conversation", id.toString(), Map.of());
        return store.messages(id, 100);
    }

    @PostMapping("/{id}/takeover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void takeover(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        store.setHandover(id, "HUMAN", p.userId());
        audit.record(p.userId(), p.email(), "CONVERSATION_TAKEN_OVER", "conversation", id.toString(), Map.of());
    }

    @PostMapping("/{id}/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        store.setHandover(id, "BOT", null);
        audit.record(p.userId(), p.email(), "CONVERSATION_RELEASED", "conversation", id.toString(), Map.of());
    }

    @PostMapping("/{id}/reply")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, UUID> reply(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ReplyRequest r) {
        var summary = store.find(id).orElseThrow(() -> ApiException.notFound("Conversation"));
        if (!"HUMAN".equals(summary.handover()) || !p.userId().equals(summary.assignedTo()))
            throw ApiException.conflict("NOT_ASSIGNED", "Take over the conversation before replying");
        Instant last = summary.lastInboundAt();
        if (last == null || Duration.between(last, clock.instant()).compareTo(OutboxService.SESSION_WINDOW) > 0)
            throw ApiException.conflict("OUTSIDE_24H_WINDOW", "More than 24 hours since the customer's last message: WhatsApp only allows an approved template now");
        UUID msg = store.enqueue(id, r.text().trim(), p.userId());
        audit.record(p.userId(), p.email(), "CONVERSATION_REPLY_QUEUED", "conversation", id.toString(), Map.of("length", r.text().length()));
        return Map.of("id", msg);
    }
}
