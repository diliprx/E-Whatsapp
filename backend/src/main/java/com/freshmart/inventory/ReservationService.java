package com.freshmart.inventory;

import com.freshmart.catalogue.CatalogueService;
import com.freshmart.catalogue.Quantity;
import com.freshmart.common.ApiException;
import com.freshmart.store.StoreContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * Stock reservation lifecycle used by cart/checkout (Phase 3). Internal API: the tenant comes from {@link StoreContext},
 * never from a parameter. Reserve is idempotent per key; a reservation resolves exactly once.
 */
@Service
public class ReservationService {
    public record Reservation(UUID id, UUID productId, BigDecimal quantity, String status, java.time.Instant expiresAt) {}
    private static final Duration MAX_TTL = Duration.ofHours(24);

    private final InventoryRepository repo;
    private final CatalogueService catalogue;
    private final Clock clock;

    public ReservationService(InventoryRepository repo, CatalogueService catalogue, Clock clock) {
        this.repo = repo; this.catalogue = catalogue; this.clock = clock;
    }

    @Transactional
    public Reservation reserve(UUID productId, Quantity quantity, String ownerRef, Duration ttl, String idempotencyKey) {
        UUID store = StoreContext.require();
        if (idempotencyKey == null || idempotencyKey.length() < 8) throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "An idempotency key of at least 8 characters is required");
        if (ownerRef == null || ownerRef.isBlank() || ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(MAX_TTL) > 0)
            throw ApiException.badRequest("INVALID_RESERVATION", "Invalid owner or time-to-live");
        var product = catalogue.info(store, productId);
        if (!product.active()) throw ApiException.conflict("PRODUCT_INACTIVE", "Product is not available");
        quantity.requireType(product.unitType());

        var now = clock.instant();
        UUID id = UUID.randomUUID();
        var inserted = repo.insertReservation(store, id, productId, quantity.base(), ownerRef, idempotencyKey, now.plus(ttl), now);
        if (inserted.isEmpty()) {                                  // same key seen before: return the original, change nothing
            var existing = repo.reservationByKey(store, idempotencyKey).orElseThrow();
            if (!existing.productId().equals(productId) || existing.quantity().compareTo(quantity.base()) != 0)
                throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency key was used for a different request");
            return view(existing);
        }
        var after = repo.reserve(store, productId, quantity.base())
                .orElseThrow(() -> ApiException.conflict("INSUFFICIENT_STOCK", "Not enough stock available"));   // rolls back the insert
        repo.insertMovement(store, productId, "RESERVE", BigDecimal.ZERO, quantity.base(), after, "reservation", id.toString(), ownerRef, null, null, now);
        return new Reservation(id, productId, quantity.base(), "ACTIVE", now.plus(ttl));
    }

    /** Releases stock back to sale (payment failed / checkout abandoned). Idempotent for already released/expired reservations. */
    @Transactional
    public void release(UUID reservationId, String reason) {
        UUID store = StoreContext.require();
        var won = repo.resolve(store, reservationId, "RELEASED", reason, clock.instant());
        if (won.isPresent()) { returnStock(store, won.get(), "RELEASE", reason, false); return; }
        var r = repo.reservation(store, reservationId).orElseThrow(() -> ApiException.notFound("Reservation"));
        if (r.status().equals("COMMITTED")) throw ApiException.conflict("ALREADY_COMMITTED", "Reservation already converted to a sale");
    }

    /** Converts the reservation into a sale: removes the units from on-hand for good. Succeeds exactly once. */
    @Transactional
    public void commit(UUID reservationId, String orderRef) {
        UUID store = StoreContext.require();
        var won = repo.resolve(store, reservationId, "COMMITTED", orderRef, clock.instant());
        if (won.isEmpty()) {
            var r = repo.reservation(store, reservationId).orElseThrow(() -> ApiException.notFound("Reservation"));
            throw ApiException.conflict("RESERVATION_" + r.status(), "Reservation is no longer active");
        }
        returnStock(store, won.get(), "SALE", orderRef, true);
    }

    /** Sweeps expired reservations for the current store. Safe to run concurrently and repeatedly. */
    @Transactional
    public int expireDue(int batch) {
        UUID store = StoreContext.require();
        var now = clock.instant();
        int n = 0;
        for (UUID id : repo.lockDue(store, now, batch)) {
            var won = repo.resolve(store, id, "EXPIRED", "expired", now);
            if (won.isPresent()) { returnStock(store, won.get(), "RELEASE", "expired", false); n++; }
        }
        return n;
    }

    /** Extends (never shortens) an active reservation, e.g. while staff verify a customer's payment. */
    @Transactional
    public void extend(UUID reservationId, java.time.Instant until) {
        UUID store = StoreContext.require();
        if (until.isAfter(clock.instant().plus(Duration.ofHours(24)))) throw ApiException.badRequest("INVALID_EXTENSION", "Extension too long");
        repo.extendReservation(store, reservationId, until);
    }

    /** Puts units of a cancelled, already-sold order back on the shelf (compensating RETURN movement). Callers guard it to run once. */
    @Transactional
    public void restock(UUID productId, BigDecimal baseQty, String orderRef) {
        UUID store = StoreContext.require();
        repo.ensureRow(store, productId);
        var after = repo.changeOnHand(store, productId, baseQty).orElseThrow(() -> ApiException.conflict("RESTOCK_FAILED", "Could not restock"));
        repo.insertMovement(store, productId, "RETURN", baseQty, BigDecimal.ZERO, after, "order", orderRef, "order cancelled", null, null, clock.instant());
    }

    private void returnStock(UUID store, InventoryRepository.ReservationRow r, String type, String ref, boolean consume) {
        var after = repo.releaseReserved(store, r.productId(), r.quantity(), consume);
        repo.insertMovement(store, r.productId(), type, consume ? r.quantity().negate() : BigDecimal.ZERO, r.quantity().negate(), after,
                "reservation", r.id().toString(), ref, null, null, clock.instant());
    }

    private static Reservation view(InventoryRepository.ReservationRow r) { return new Reservation(r.id(), r.productId(), r.quantity(), r.status(), r.expiresAt()); }
}
