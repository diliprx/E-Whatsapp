package com.freshmart.promotion;

import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Coupons, loyalty and the marketing audience. Money-affecting changes (creating a coupon, adjusting points) need COUPON_MANAGE and a fresh MFA step-up. */
@RestController
@RequestMapping("/api/v1/admin")
public class PromotionController {
    public record ActiveRequest(@NotNull Boolean active) {}
    public record AdjustRequest(@NotNull Integer points, @NotNull @Size(min = 5, max = 200) String reason) {}
    private final PromotionAdminService admin;
    private final PromotionService promotions;

    public PromotionController(PromotionAdminService admin, PromotionService promotions) { this.admin = admin; this.promotions = promotions; }

    @GetMapping("/coupons")
    @PreAuthorize("hasAuthority('COUPON_MANAGE')")
    public List<PromotionAdminService.CouponView> list() { return admin.list(); }

    @PostMapping("/coupons")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('COUPON_MANAGE') and @mfaGuard.recent(authentication)")
    public PromotionAdminService.CouponView create(@AuthenticationPrincipal AdminPrincipal p, @Valid @RequestBody PromotionAdminService.NewCoupon n) { return admin.create(p, n); }

    @PostMapping("/coupons/{id}/active")
    @PreAuthorize("hasAuthority('COUPON_MANAGE')")
    public PromotionAdminService.CouponView active(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody ActiveRequest r) { return admin.setActive(p, id, r.active()); }

    @GetMapping("/coupons/{id}/redemptions")
    @PreAuthorize("hasAuthority('COUPON_MANAGE')")
    public List<PromotionAdminService.Redemption> redemptions(@PathVariable UUID id) { return admin.redemptions(id); }

    @GetMapping("/loyalty/customers/{id}")
    @PreAuthorize("hasAuthority('COUPON_MANAGE')")
    public PromotionAdminService.LoyaltyView loyalty(@PathVariable UUID id) { return admin.loyalty(id); }

    @PostMapping("/loyalty/customers/{id}/adjust")
    @PreAuthorize("hasAuthority('COUPON_MANAGE') and @mfaGuard.recent(authentication)")
    public Map<String, Integer> adjust(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody AdjustRequest r) {
        return Map.of("balance", promotions.adjust(p.userId(), p.email(), id, r.points(), r.reason()));
    }

    @GetMapping("/marketing/audience")
    @PreAuthorize("hasAuthority('COUPON_MANAGE')")
    public Map<String, Object> audience() {
        return Map.of("optedInCustomers", admin.marketingAudience(), "sendingImplemented", false);
    }
}
