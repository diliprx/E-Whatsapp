package com.freshmart.purchasing;

import com.freshmart.finance.Accounts;
import com.freshmart.finance.LedgerService;
import com.freshmart.inventory.InventoryService;
import com.freshmart.orders.OrderService;
import com.freshmart.store.StoreContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Freezes the cost of goods sold when a payment is verified: Dr COGS / Cr Inventory. Items with no known cost are recorded as un-costed and reported, never guessed. */
@Service
public class CogsService {
    private final JdbcClient jdbc;
    private final OrderService orders;
    private final InventoryService inventory;
    private final LedgerService ledger;
    private final Clock clock;

    public CogsService(JdbcClient jdbc, OrderService orders, InventoryService inventory, LedgerService ledger, Clock clock) {
        this.jdbc = jdbc; this.orders = orders; this.inventory = inventory; this.ledger = ledger; this.clock = clock;
    }

    @Transactional
    public BigDecimal recordSale(UUID orderId, UUID actor) {
        UUID store = StoreContext.require();
        BigDecimal total = BigDecimal.ZERO;
        for (var item : orders.get(store, orderId).items()) {
            var unit = inventory.unitCost(store, item.productId());
            BigDecimal cost = unit.map(u -> item.quantityBase().multiply(u).setScale(2, RoundingMode.HALF_UP)).orElse(BigDecimal.ZERO.setScale(2));
            jdbc.sql("INSERT INTO order_item_costs(order_id, product_id, store_id, unit_cost, cost_total, costed, created_at) VALUES (:o,:p,:s,:u,:c,:k,:at)")
                    .param("o", orderId).param("p", item.productId()).param("s", store).param("u", unit.orElse(null)).param("c", cost).param("k", unit.isPresent())
                    .param("at", Timestamp.from(clock.instant())).update();
            total = total.add(cost);
        }
        if (total.signum() > 0)
            ledger.post("order", orderId, "COGS", "Cost of goods sold", actor, List.of(LedgerService.Line.dr(Accounts.COGS, total), LedgerService.Line.cr(Accounts.INVENTORY, total)));
        return total;
    }
}
