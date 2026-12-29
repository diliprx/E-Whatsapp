package com.freshmart.inventory;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * All stock mutations are single conditional UPDATE statements: the WHERE clause is the invariant check, so concurrent
 * transactions can never both consume the last unit (row lock + re-evaluation under READ COMMITTED), and CHECK constraints
 * are a second line of defence.
 */
@Repository
public class InventoryRepository {
    public record Stock(BigDecimal onHand, BigDecimal reserved) {}
    public record ReservationRow(UUID id, UUID productId, BigDecimal quantity, String status, String ownerRef, Instant expiresAt) {}

    private final JdbcClient jdbc;

    public InventoryRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public void ensureRow(UUID store, UUID product) {
        jdbc.sql("INSERT INTO inventory(product_id, store_id) VALUES (:p,:s) ON CONFLICT (product_id) DO NOTHING").param("p", product).param("s", store).update();
    }

    /** @return new stock if the change kept on_hand >= reserved (and >= 0), empty otherwise. */
    public Optional<Stock> changeOnHand(UUID store, UUID product, BigDecimal delta) {
        return jdbc.sql("""
                UPDATE inventory SET on_hand_qty = on_hand_qty + :d, version = version + 1
                WHERE product_id=:p AND store_id=:s AND on_hand_qty + :d >= reserved_qty AND on_hand_qty + :d >= 0
                RETURNING on_hand_qty, reserved_qty""")
                .param("d", delta).param("p", product).param("s", store)
                .query((rs, n) -> new Stock(rs.getBigDecimal(1), rs.getBigDecimal(2))).optional();
    }

    public Optional<BigDecimal> avgCost(UUID store, UUID product) {
        return jdbc.sql("SELECT avg_cost FROM inventory WHERE product_id=:p AND store_id=:s AND avg_cost IS NOT NULL").param("p", product).param("s", store).query(BigDecimal.class).optional();
    }

    /** Adds stock and re-averages cost: (onHand x currentAvg + qty x unit) / (onHand + qty). Un-costed existing stock is valued at std (or this unit cost). */
    public Stock receiveCosted(UUID store, UUID product, BigDecimal qty, BigDecimal unitCost, BigDecimal stdCost) {
        return jdbc.sql("""
                UPDATE inventory SET on_hand_qty = on_hand_qty + :q,
                  avg_cost = round((on_hand_qty * coalesce(avg_cost, CAST(:std AS numeric), :u) + :q * :u) / (on_hand_qty + :q), 6), version = version + 1
                WHERE product_id=:p AND store_id=:s RETURNING on_hand_qty, reserved_qty""")
                .param("q", qty).param("u", unitCost).param("std", stdCost).param("p", product).param("s", store)
                .query((rs, n) -> new Stock(rs.getBigDecimal(1), rs.getBigDecimal(2))).single();
    }

    /** Reverses a costed receipt (void). Only possible while the units are still free (not sold, not reserved). */
    public Optional<Stock> unreceiveCosted(UUID store, UUID product, BigDecimal qty, BigDecimal unitCost) {
        return jdbc.sql("""
                UPDATE inventory SET on_hand_qty = on_hand_qty - :q,
                  avg_cost = CASE WHEN avg_cost IS NULL OR on_hand_qty - :q <= 0 THEN avg_cost
                                  ELSE greatest(round((on_hand_qty * avg_cost - :q * :u) / (on_hand_qty - :q), 6), 0) END, version = version + 1
                WHERE product_id=:p AND store_id=:s AND on_hand_qty - :q >= reserved_qty AND on_hand_qty - :q >= 0 RETURNING on_hand_qty, reserved_qty""")
                .param("q", qty).param("u", unitCost).param("p", product).param("s", store)
                .query((rs, n) -> new Stock(rs.getBigDecimal(1), rs.getBigDecimal(2))).optional();
    }

    public Optional<Stock> reserve(UUID store, UUID product, BigDecimal qty) {
        return jdbc.sql("""
                UPDATE inventory SET reserved_qty = reserved_qty + :q, version = version + 1
                WHERE product_id=:p AND store_id=:s AND on_hand_qty - reserved_qty >= :q
                RETURNING on_hand_qty, reserved_qty""")
                .param("q", qty).param("p", product).param("s", store)
                .query((rs, n) -> new Stock(rs.getBigDecimal(1), rs.getBigDecimal(2))).optional();
    }

    public Stock releaseReserved(UUID store, UUID product, BigDecimal qty, boolean consume) {
        return jdbc.sql("""
                UPDATE inventory SET reserved_qty = reserved_qty - :q, on_hand_qty = on_hand_qty - CASE WHEN :consume THEN :q ELSE 0 END, version = version + 1
                WHERE product_id=:p AND store_id=:s AND reserved_qty >= :q
                RETURNING on_hand_qty, reserved_qty""")
                .param("q", qty).param("consume", consume).param("p", product).param("s", store)
                .query((rs, n) -> new Stock(rs.getBigDecimal(1), rs.getBigDecimal(2))).single();
    }

    public void insertMovement(UUID store, UUID product, String type, BigDecimal qtyDelta, BigDecimal reservedDelta, Stock after,
                               String refType, String refId, String reason, UUID actor, String idemKey, Instant at) {
        jdbc.sql("""
                INSERT INTO inventory_movements(id, store_id, product_id, movement_type, qty_delta, reserved_delta, on_hand_after, reserved_after,
                  reference_type, reference_id, reason, actor_user_id, idempotency_key, created_at)
                VALUES (:id,:s,:p,:t,:qd,:rd,:oh,:rs,:rt,:ri,:reason,:actor,:key,:at)""")
                .param("id", UUID.randomUUID()).param("s", store).param("p", product).param("t", type).param("qd", qtyDelta).param("rd", reservedDelta)
                .param("oh", after.onHand()).param("rs", after.reserved()).param("rt", refType).param("ri", refId).param("reason", reason)
                .param("actor", actor).param("key", idemKey).param("at", Timestamp.from(at)).update();
    }

    public boolean movementKeyExists(UUID store, String key) {
        return jdbc.sql("SELECT count(*) FROM inventory_movements WHERE store_id=:s AND idempotency_key=:k").param("s", store).param("k", key).query(Long.class).single() > 0;
    }

    public void setThreshold(UUID store, UUID product, BigDecimal threshold) {
        jdbc.sql("UPDATE inventory SET reorder_threshold=:t, version=version+1 WHERE product_id=:p AND store_id=:s").param("t", threshold).param("p", product).param("s", store).update();
    }

    public List<Map<String, Object>> stockList(UUID store, boolean lowOnly, int limit, int offset) {
        return jdbc.sql("""
                SELECT p.id AS product_id, p.sku, p.name, p.unit_type, p.active, coalesce(i.on_hand_qty,0) AS on_hand, coalesce(i.reserved_qty,0) AS reserved,
                       coalesce(i.on_hand_qty,0) - coalesce(i.reserved_qty,0) AS available, coalesce(i.reorder_threshold,0) AS reorder_threshold,
                       (coalesce(i.on_hand_qty,0) - coalesce(i.reserved_qty,0)) <= coalesce(i.reorder_threshold,0) AS low_stock
                FROM products p LEFT JOIN inventory i ON i.product_id = p.id AND i.store_id = p.store_id
                WHERE p.store_id=:s AND p.active AND (NOT :low OR (coalesce(i.on_hand_qty,0) - coalesce(i.reserved_qty,0)) <= coalesce(i.reorder_threshold,0))
                ORDER BY p.name, p.id LIMIT :l OFFSET :o""")
                .param("s", store).param("low", lowOnly).param("l", limit).param("o", offset).query().listOfRows();
    }

    public List<Map<String, Object>> movements(UUID store, UUID product, Instant before, int limit) {
        return jdbc.sql("""
                SELECT id, movement_type, qty_delta, reserved_delta, on_hand_after, reserved_after, reference_type, reference_id, reason, actor_user_id, created_at
                FROM inventory_movements WHERE store_id=:s AND product_id=:p AND (CAST(:b AS timestamptz) IS NULL OR created_at < :b)
                ORDER BY created_at DESC, id LIMIT :l""")
                .param("s", store).param("p", product).param("b", before == null ? null : Timestamp.from(before)).param("l", limit).query().listOfRows();
    }

    // ---- reservations
    public Optional<UUID> insertReservation(UUID store, UUID id, UUID product, BigDecimal qty, String owner, String idemKey, Instant expires, Instant now) {
        return jdbc.sql("""
                INSERT INTO stock_reservations(id, store_id, product_id, quantity, owner_ref, idempotency_key, expires_at, created_at)
                VALUES (:id,:s,:p,:q,:o,:k,:e,:c) ON CONFLICT (store_id, idempotency_key) DO NOTHING RETURNING id""")
                .param("id", id).param("s", store).param("p", product).param("q", qty).param("o", owner).param("k", idemKey)
                .param("e", Timestamp.from(expires)).param("c", Timestamp.from(now)).query(UUID.class).optional();
    }

    public Optional<ReservationRow> reservationByKey(UUID store, String key) {
        return jdbc.sql("SELECT id, product_id, quantity, status, owner_ref, expires_at FROM stock_reservations WHERE store_id=:s AND idempotency_key=:k")
                .param("s", store).param("k", key).query(this::mapReservation).optional();
    }

    public Optional<ReservationRow> reservation(UUID store, UUID id) {
        return jdbc.sql("SELECT id, product_id, quantity, status, owner_ref, expires_at FROM stock_reservations WHERE store_id=:s AND id=:id")
                .param("s", store).param("id", id).query(this::mapReservation).optional();
    }

    /** Resolves exactly once: only the transaction that flips ACTIVE wins (DB trigger enforces the same rule). */
    public Optional<ReservationRow> resolve(UUID store, UUID id, String newStatus, String ref, Instant at) {
        return jdbc.sql("""
                UPDATE stock_reservations SET status=:st, resolved_at=:at, resolution_ref=:ref
                WHERE id=:id AND store_id=:s AND status='ACTIVE' RETURNING id, product_id, quantity, status, owner_ref, expires_at""")
                .param("st", newStatus).param("at", Timestamp.from(at)).param("ref", ref).param("id", id).param("s", store).query(this::mapReservation).optional();
    }

    /** Due reservations, locked so parallel sweepers (or several app instances) skip each other's rows. */
    public List<UUID> lockDue(UUID store, Instant now, int limit) {
        return jdbc.sql("SELECT id FROM stock_reservations WHERE store_id=:s AND status='ACTIVE' AND expires_at <= :now ORDER BY expires_at LIMIT :l FOR UPDATE SKIP LOCKED")
                .param("s", store).param("now", Timestamp.from(now)).param("l", limit).query(UUID.class).list();
    }

    public int extendReservation(UUID store, UUID id, Instant until) {
        return jdbc.sql("UPDATE stock_reservations SET expires_at=:e WHERE id=:id AND store_id=:s AND status='ACTIVE' AND expires_at < :e")
                .param("e", Timestamp.from(until)).param("id", id).param("s", store).update();
    }

    private ReservationRow mapReservation(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ReservationRow((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getBigDecimal(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant());
    }
}
