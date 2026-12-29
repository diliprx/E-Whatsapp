package com.freshmart.purchasing;

import com.freshmart.common.ApiException;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Profit and stock-value reports. Everything is derived from the ledger and costed stock; nothing is estimated. */
@RestController
@RequestMapping("/api/v1/admin/reports")
public class ProfitReportController {
    public record Profit(BigDecimal revenue, BigDecimal cogs, BigDecimal grossProfit, BigDecimal grossMarginPercent, BigDecimal writeOffs, BigDecimal expenses,
                         BigDecimal overShort, BigDecimal netProfit, long unCostedItems, String note) {}
    public record ValuationLine(UUID productId, String sku, String name, BigDecimal onHandBase, String baseUnit, BigDecimal unitCost, BigDecimal value, boolean costed) {}
    public record Valuation(List<ValuationLine> lines, BigDecimal physicalValue, BigDecimal ledgerInventoryBalance, BigDecimal variance, long unCostedProducts) {}
    private static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Kolkata");

    private final LedgerService ledger;
    private final JdbcClient jdbc;

    public ProfitReportController(LedgerService ledger, JdbcClient jdbc) { this.ledger = ledger; this.jdbc = jdbc; }

    @GetMapping("/profit")
    @PreAuthorize("hasAuthority('FINANCE_VIEW')")
    @Transactional(readOnly = true)
    public Profit profit(@AuthenticationPrincipal AdminPrincipal p, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (to.isBefore(from)) throw ApiException.badRequest("INVALID_RANGE", "'to' is before 'from'");
        Instant f = from.atStartOfDay(SHOP_ZONE).toInstant(), t = to.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant();
        Map<String, LedgerService.AccountTotal> a = new HashMap<>();
        ledger.report(f, t).accounts().forEach(x -> a.put(x.code(), x));
        BigDecimal revenue = cr(a, "4000").add(cr(a, "4100"));
        BigDecimal cogs = dr(a, "5000");
        BigDecimal gross = revenue.subtract(cogs);
        BigDecimal margin = revenue.signum() == 0 ? BigDecimal.ZERO.setScale(2) : gross.multiply(new BigDecimal("100")).divide(revenue, 2, RoundingMode.HALF_UP);
        BigDecimal writeOffs = dr(a, "5100"), expenses = dr(a, "6000"), overShort = dr(a, "6100");
        long unCosted = jdbc.sql("SELECT count(*) FROM order_item_costs WHERE store_id=:s AND NOT costed AND created_at >= :f AND created_at < :t")
                .param("s", p.storeId()).param("f", Timestamp.from(f)).param("t", Timestamp.from(t)).query(Long.class).single();
        return new Profit(revenue, cogs, gross, margin, writeOffs, expenses, overShort, gross.subtract(writeOffs).subtract(expenses).subtract(overShort), unCosted,
                unCosted > 0 ? "Some sold items had no known cost; their cost is NOT included, so profit is overstated until costs are entered." : "All sold items were costed.");
    }

    @GetMapping("/inventory-valuation")
    @PreAuthorize("hasAuthority('FINANCE_VIEW')")
    @Transactional(readOnly = true)
    public Valuation valuation(@AuthenticationPrincipal AdminPrincipal p) {
        List<ValuationLine> lines = jdbc.sql("""
                SELECT pr.id, pr.sku, pr.name, pr.unit_type, i.on_hand_qty,
                       coalesce(CASE WHEN i.avg_cost > 0 THEN i.avg_cost END, CASE WHEN pr.cost_price > 0 THEN round(pr.cost_price / pr.price_unit_qty, 6) END) AS unit_cost
                FROM inventory i JOIN products pr ON pr.id = i.product_id AND pr.store_id = i.store_id
                WHERE i.store_id=:s AND i.on_hand_qty > 0 ORDER BY pr.name, pr.id""").param("s", p.storeId())
                .query((rs, n) -> {
                    BigDecimal qty = rs.getBigDecimal(5), unit = rs.getBigDecimal(6);
                    String base = switch (rs.getString(4)) { case "WEIGHT" -> "g"; case "VOLUME" -> "ml"; default -> "piece"; };
                    return new ValuationLine((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), qty, base, unit,
                            unit == null ? BigDecimal.ZERO.setScale(2) : qty.multiply(unit).setScale(2, RoundingMode.HALF_UP), unit != null);
                }).list();
        BigDecimal physical = lines.stream().map(ValuationLine::value).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal book = ledger.balance("1200", null);
        return new Valuation(lines, physical, book, physical.subtract(book), lines.stream().filter(l -> !l.costed()).count());
    }

    private static BigDecimal dr(Map<String, LedgerService.AccountTotal> a, String c) { var x = a.get(c); return x == null ? BigDecimal.ZERO.setScale(2) : x.debit().subtract(x.credit()); }
    private static BigDecimal cr(Map<String, LedgerService.AccountTotal> a, String c) { return dr(a, c).negate(); }
}
