package com.freshmart.payment;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

/** Verification and refund payout need PAYMENT_VERIFY AND a fresh MFA step-up; approval needs REFUND_APPROVE AND fresh MFA. */
@RestController
@RequestMapping("/api/v1/admin")
public class PaymentController {
    public record VerifyRequest(String bankReference, @NotNull BigDecimal amount) {}
    public record RecordRequest(@NotBlank String method, String bankReference, @NotNull BigDecimal amount) {}
    public record ReasonRequest(@NotBlank @Size(max = 300) String reason) {}
    public record NoteRequest(@Size(max = 300) String note) {}
    public record PayoutRequest(@NotBlank String payoutReference) {}

    private final PaymentService payments;
    private final RefundService refunds;

    public PaymentController(PaymentService payments, RefundService refunds) { this.payments = payments; this.refunds = refunds; }

    @GetMapping("/payments")
    @PreAuthorize("hasAuthority('PAYMENT_VIEW')")
    public List<PaymentService.PaymentView> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(required = false) String status,
                                                 @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return payments.list(p.storeId(), status, page, size);
    }

    @PostMapping("/payments/{id}/verify")
    @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")
    public PaymentService.PaymentView verify(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody VerifyRequest r) {
        return payments.verify(p, id, r.bankReference(), r.amount());
    }

    @PostMapping("/payments/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")
    public void reject(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ReasonRequest r) { payments.reject(p, id, r.reason()); }

    @PostMapping("/orders/{orderId}/payments/record")
    @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")
    public PaymentService.PaymentView record(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID orderId, @Valid @RequestBody RecordRequest r) {
        return payments.recordAndVerify(p, orderId, r.method(), r.bankReference(), r.amount());
    }

    @GetMapping("/refunds")
    @PreAuthorize("hasAuthority('PAYMENT_VIEW')")
    public List<RefundService.RefundView> refunds(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(required = false) String status) { return refunds.list(p.storeId(), status); }

    @PostMapping("/orders/{orderId}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ORDER_MANAGE')")
    public Map<String, UUID> requestRefund(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID orderId, @Valid @RequestBody ReasonRequest r) {
        return Map.of("id", refunds.request(p, orderId, r.reason()));
    }

    @PostMapping("/refunds/{id}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('REFUND_APPROVE') and @mfaGuard.recent(authentication)")
    public void approve(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody NoteRequest r) { refunds.approve(p, id, r.note()); }

    @PostMapping("/refunds/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('REFUND_APPROVE') and @mfaGuard.recent(authentication)")
    public void rejectRefund(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ReasonRequest r) { refunds.reject(p, id, r.reason()); }

    @PostMapping("/refunds/{id}/mark-paid")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")
    public void markPaid(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody PayoutRequest r) { refunds.markPaid(p, id, r.payoutReference()); }
}
