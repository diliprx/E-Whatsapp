package com.freshmart.orders;

import com.freshmart.catalogue.*;
import com.freshmart.common.ApiException;
import com.freshmart.store.StoreContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.sql.Timestamp;
import java.util.*;

/** Server-side cart: product + quantity only. Prices are never stored in or accepted for a cart. Internal API (WhatsApp flow, Phase 5). */
@Service
public class CartService {
    public record CartView(List<PricingEngine.PricedLine> lines, BigDecimal subtotal, BigDecimal taxIncluded, boolean indicative) {}
    private static final int MAX_LINES = 50;

    private final JdbcClient jdbc;
    private final CatalogueService catalogue;
    private final Clock clock;

    public CartService(JdbcClient jdbc, CatalogueService catalogue, Clock clock) { this.jdbc = jdbc; this.catalogue = catalogue; this.clock = clock; }

    @Transactional
    public void setQuantity(UUID customerId, UUID productId, BigDecimal value, Unit unit) { put(customerId, productId, value, unit, false); }

    /** Adds to what is already in the cart (chat flow: "2 kg tomato" twice = 4 kg). */
    @Transactional
    public void addQuantity(UUID customerId, UUID productId, BigDecimal value, Unit unit) { put(customerId, productId, value, unit, true); }

    private void put(UUID customerId, UUID productId, BigDecimal value, Unit unit, boolean add) {
        UUID store = StoreContext.require();
        var product = catalogue.pricingRow(store, productId).orElseThrow(() -> ApiException.notFound("Product"));
        if (!product.active()) throw ApiException.conflict("PRODUCT_INACTIVE", "Product is not available");
        Quantity q = Quantity.of(value, unit).requireType(UnitType.valueOf(product.unitType()));
        if (add) {
            BigDecimal existing = jdbc.sql("SELECT ci.quantity FROM cart_items ci JOIN carts c ON c.id = ci.cart_id WHERE c.store_id=:s AND c.customer_id=:c AND ci.product_id=:p")
                    .param("s", store).param("c", customerId).param("p", productId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
            q = Quantity.ofBase(existing.add(q.base()), q.type());          // re-validates the 10,000 kg ceiling
        }
        UUID cart = cartId(store, customerId, true);
        jdbc.sql("SELECT id FROM carts WHERE id=:c FOR UPDATE").param("c", cart).query(UUID.class).single();       // serialise edits of one cart
        boolean exists = jdbc.sql("SELECT count(*) FROM cart_items WHERE cart_id=:c AND product_id=:p").param("c", cart).param("p", productId).query(Long.class).single() > 0;
        if (!exists && jdbc.sql("SELECT count(*) FROM cart_items WHERE cart_id=:c").param("c", cart).query(Long.class).single() >= MAX_LINES)
            throw ApiException.conflict("CART_FULL", "A cart can hold at most " + MAX_LINES + " different items");
        jdbc.sql("""
                INSERT INTO cart_items(cart_id, store_id, product_id, quantity) VALUES (:c,:s,:p,:q)
                ON CONFLICT (cart_id, product_id) DO UPDATE SET quantity = EXCLUDED.quantity""")
                .param("c", cart).param("s", store).param("p", productId).param("q", q.base()).update();
        touch(cart);
    }

    @Transactional
    public void remove(UUID customerId, UUID productId) {
        UUID store = StoreContext.require();
        UUID cart = cartId(store, customerId, false);
        if (cart == null) return;
        jdbc.sql("DELETE FROM cart_items WHERE cart_id=:c AND product_id=:p").param("c", cart).param("p", productId).update();
        touch(cart);
    }

    @Transactional
    public void clear(UUID customerId) {
        UUID store = StoreContext.require();
        UUID cart = cartId(store, customerId, false);
        if (cart != null) jdbc.sql("DELETE FROM cart_items WHERE cart_id=:c").param("c", cart).update();
    }

    /** Indicative total at CURRENT prices, without delivery. The binding price is the checkout snapshot. */
    @Transactional(readOnly = true)
    public CartView view(UUID customerId) {
        UUID store = StoreContext.require();
        var lines = lines(store, customerId);
        if (lines.isEmpty()) return new CartView(List.of(), BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2), true);
        var priced = PricingEngine.price(lines, PricingEngine.Delivery.PICKUP);
        return new CartView(priced.lines(), priced.subtotal(), priced.taxIncluded(), true);
    }

    List<PricingEngine.Line> lines(UUID store, UUID customerId) {
        var rows = jdbc.sql("""
                SELECT ci.product_id, ci.quantity FROM cart_items ci JOIN carts c ON c.id = ci.cart_id
                WHERE c.store_id=:s AND c.customer_id=:c ORDER BY ci.product_id""")
                .param("s", store).param("c", customerId).query((rs, i) -> Map.entry((UUID) rs.getObject(1), rs.getBigDecimal(2))).list();
        List<PricingEngine.Line> out = new ArrayList<>();
        for (var e : rows) {
            var p = catalogue.pricingRow(store, e.getKey()).orElseThrow(() -> ApiException.notFound("Product"));
            if (!p.active()) throw ApiException.conflict("PRODUCT_INACTIVE", p.name() + " is no longer available");
            out.add(new PricingEngine.Line(p.id(), p.sku(), p.name(), p.unitType(), p.priceUnitQty(), p.sellingPrice(), p.taxClass(), p.gstRate(), p.hsnCode(), e.getValue()));
        }
        return out;
    }

    private UUID cartId(UUID store, UUID customerId, boolean create) {
        if (create) {
            return jdbc.sql("""
                    INSERT INTO carts(id, store_id, customer_id, updated_at) VALUES (:id,:s,:c,:now)
                    ON CONFLICT (store_id, customer_id) DO UPDATE SET updated_at = EXCLUDED.updated_at RETURNING id""")
                    .param("id", UUID.randomUUID()).param("s", store).param("c", customerId).param("now", Timestamp.from(clock.instant())).query(UUID.class).single();
        }
        return jdbc.sql("SELECT id FROM carts WHERE store_id=:s AND customer_id=:c").param("s", store).param("c", customerId).query(UUID.class).optional().orElse(null);
    }

    private void touch(UUID cart) { jdbc.sql("UPDATE carts SET updated_at=:n WHERE id=:c").param("n", Timestamp.from(clock.instant())).param("c", cart).update(); }
}
