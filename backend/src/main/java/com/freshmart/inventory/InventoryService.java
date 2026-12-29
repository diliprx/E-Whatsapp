package com.freshmart.inventory;

import com.freshmart.audit.AuditService;
import com.freshmart.catalogue.CatalogueService;
import com.freshmart.catalogue.Quantity;
import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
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

    public InventoryService(InventoryRepository repo, CatalogueService catalogue, AuditService audit, Clock clock) {
        this.repo = repo; this.catalogue = catalogue; this.audit = audit; this.clock = clock;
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
}
