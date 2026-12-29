package com.freshmart.inventory;

import com.freshmart.audit.AuditService;
import com.freshmart.catalogue.CatalogueService;
import com.freshmart.catalogue.Quantity;
import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
import com.freshmart.finance.Accounts;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/** Staff-driven stock changes. Every change appends an immutable movement; mistakes are fixed with compensating movements. */
@Service
public class InventoryService {
    public enum Kind {
        OPENING(1), RECEIPT(1), RETURN(1), SPOILAGE(-1), ADJUSTMENT_UP(1), ADJUSTMENT_DOWN(-1);
        final int sign;
        Kind(int sign) { this.sign = sign; }
        String movementType() { return name().startsWith("ADJUSTMENT") ? "ADJUSTMENT" : name(); }
    }

    private final InventoryRepository repo;
    private final CatalogueService catalogue;
    private final AuditService audit;
    private final Clock clock;
    private final LedgerService ledger;

    public InventoryService(InventoryRepository repo, CatalogueService catalogue, AuditService audit, Clock clock, LedgerService ledger) {
        this.repo = repo; this.catalogue = catalogue; this.audit = audit; this.clock = clock; this.ledger = ledger;
    }

    @Transactional
    public InventoryRepository.Stock adjust(AdminPrincipal p, UUID productId, Kind kind, BigDecimal value, Unit unit, String reason, String idempotencyKey) {
        var product = catalogue.info(p.storeId(), productId);
        Quantity q = Quantity.of(value, unit).requireType(product.unitType());
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        if (idempotencyKey != null && repo.movementKeyExists(p.storeId(), idempotencyKey)) {
            throw ApiException.conflict("DUPLICATE_REQUEST", "This adjustment was already applied");
        }
        repo.ensureRow(p.storeId(), productId);
        BigDecimal delta = q.base().multiply(BigDecimal.valueOf(kind.sign));
        var after = repo.changeOnHand(p.storeId(), productId, delta)
                .orElseThrow(() -> ApiException.conflict("INSUFFICIENT_STOCK", "Not enough free stock for this change (reserved stock cannot be removed)"));
        try {
            repo.insertMovement(p.storeId(), productId, kind.movementType(), delta, BigDecimal.ZERO, after, null, null, reason.trim(), p.userId(), idempotencyKey, clock.instant());
        } catch (DuplicateKeyException e) { throw ApiException.conflict("DUPLICATE_REQUEST", "This adjustment was already applied"); }
        audit.record(p.userId(), p.email(), "INVENTORY_" + kind.movementType(), "product", productId.toString(),
                Map.of("delta", delta, "onHandAfter", after.onHand(), "reason", reason.trim()));
        if (kind == Kind.SPOILAGE || kind == Kind.ADJUSTMENT_DOWN) {            // written-off stock is a loss at its cost (skipped, not guessed, when no cost is known)
            unitCost(p.storeId(), productId).ifPresent(u -> {
                BigDecimal loss = q.base().multiply(u).setScale(2, java.math.RoundingMode.HALF_UP);
                if (loss.signum() > 0) ledger.post("inventory-writeoff", UUID.randomUUID(), kind.name(), "Stock write-off", p.userId(),
                        List.of(LedgerService.Line.dr(Accounts.SPOILAGE, loss), LedgerService.Line.cr(Accounts.INVENTORY, loss)));
            });
        }
        return after;
    }

    @Transactional
    public void setReorderThreshold(AdminPrincipal p, UUID productId, BigDecimal value, Unit unit) {
        var product = catalogue.info(p.storeId(), productId);
        BigDecimal base = value != null && value.signum() == 0 ? BigDecimal.ZERO.setScale(3) : Quantity.of(value, unit).requireType(product.unitType()).base();
        repo.ensureRow(p.storeId(), productId);
        repo.setThreshold(p.storeId(), productId, base);
        audit.record(p.userId(), p.email(), "INVENTORY_THRESHOLD_SET", "product", productId.toString(), Map.of("threshold", base));
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> stock(AdminPrincipal p, boolean lowOnly, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return repo.stockList(p.storeId(), lowOnly, sz, Math.max(0, page) * sz);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> movements(AdminPrincipal p, UUID productId, Instant before, int limit) {
        catalogue.info(p.storeId(), productId);
        return repo.movements(p.storeId(), productId, before, Math.max(1, Math.min(limit, 100)));
    }

    /** Unit cost per BASE unit: weighted average if known, else the product's standard cost / its price unit. Empty = unknown (never guessed). */
    @Transactional(readOnly = true)
    public Optional<BigDecimal> unitCost(UUID store, UUID productId) {
        var avg = repo.avgCost(store, productId);
        if (avg.isPresent() && avg.get().signum() > 0) return avg;
        return catalogue.pricingRow(store, productId).filter(r -> r.costPrice() != null && r.costPrice().signum() > 0)
                .map(r -> r.costPrice().divide(r.priceUnitQty(), 6, java.math.RoundingMode.HALF_UP)).filter(c -> c.signum() > 0);
    }

    /** Stock in with its cost (purchase / opening stock). Returns the per-base-unit cost of this receipt. */
    @Transactional
    public BigDecimal receiveCosted(UUID store, UUID productId, Quantity q, BigDecimal lineCost, String refType, String refId, String reason, UUID actor) {
        var product = catalogue.info(store, productId);
        q.requireType(product.unitType());
        BigDecimal unit = lineCost.divide(q.base(), 6, java.math.RoundingMode.HALF_UP);
        if (unit.signum() <= 0) throw ApiException.badRequest("COST_TOO_SMALL", "Line cost is too small for the quantity");
        repo.ensureRow(store, productId);
        var after = repo.receiveCosted(store, productId, q.base(), unit, unitCost(store, productId).orElse(null));
        repo.insertMovement(store, productId, "RECEIPT", q.base(), BigDecimal.ZERO, after, refType, refId, reason, actor, null, clock.instant());
        return unit;
    }

    /** Takes a voided purchase's units back out. Refused if any were already sold or are reserved. */
    @Transactional
    public void unreceiveCosted(UUID store, UUID productId, BigDecimal baseQty, BigDecimal unitCost, String refId, UUID actor) {
        var after = repo.unreceiveCosted(store, productId, baseQty, unitCost)
                .orElseThrow(() -> ApiException.conflict("PURCHASE_STOCK_USED", "Some of this purchase has already been sold or reserved, so it cannot be voided"));
        repo.insertMovement(store, productId, "ADJUSTMENT", baseQty.negate(), BigDecimal.ZERO, after, "purchase", refId, "purchase voided", actor, null, clock.instant());
    }
}
