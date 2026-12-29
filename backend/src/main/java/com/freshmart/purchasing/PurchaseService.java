package com.freshmart.purchasing;

import com.freshmart.audit.AuditService;
import com.freshmart.catalogue.Quantity;
import com.freshmart.catalogue.Unit;
import com.freshmart.common.ApiException;
import com.freshmart.finance.Accounts;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.inventory.InventoryService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Stock receipts with cost. Records the purchase, increases stock, re-averages the product cost and posts Dr Inventory / Cr Cash|Bank|Equity,
 * all in one transaction. Purchases are immutable; a mistake is fixed by VOID (reverses stock and ledger) when the units are still unsold.
 */
@Service
public class PurchaseService {
    public record Item(UUID productId, BigDecimal quantity, String unit, BigDecimal lineCost) {}
    public record PurchaseView(UUID id, String type, UUID supplierId, String paidVia, String invoiceNo, LocalDate purchaseDate, BigDecimal total, boolean voided, Instant createdAt) {}
    private static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Kolkata");
    private static final BigDecimal MAX_LINE = new BigDecimal("10000000");

    private final JdbcClient jdbc;
    private final InventoryService inventory;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Clock clock;

    public PurchaseService(JdbcClient jdbc, InventoryService inventory, LedgerService ledger, AuditService audit, Clock clock) {
        this.jdbc = jdbc; this.inventory = inventory; this.ledger = ledger; this.audit = audit; this.clock = clock;
    }

    @Transactional
    public UUID record(AdminPrincipal p, String type, UUID supplierId, String paidVia, String invoiceNo, LocalDate date, List<Item> items) {
        UUID store = p.storeId();
        boolean opening = "OPENING_STOCK".equals(type);
        if (!opening && !"PURCHASE".equals(type)) throw ApiException.badRequest("INVALID_TYPE", "type must be PURCHASE or OPENING_STOCK");
        if (opening) { supplierId = null; paidVia = "EQUITY"; }
        else {
            if (supplierId == null) throw ApiException.badRequest("SUPPLIER_REQUIRED", "A supplier is required for a purchase");
            if (!Set.of("CASH", "BANK").contains(paidVia)) throw ApiException.badRequest("INVALID_PAID_VIA", "paidVia must be CASH or BANK");
            if (jdbc.sql("SELECT count(*) FROM suppliers WHERE id=:id AND store_id=:s AND active").param("id", supplierId).param("s", store).query(Long.class).single() == 0)
                throw ApiException.badRequest("UNKNOWN_SUPPLIER", "Supplier not found or inactive");
        }
        if (invoiceNo != null && (invoiceNo.isBlank() || invoiceNo.length() > 60)) throw ApiException.badRequest("INVALID_INVOICE", "Invoice number must be 1-60 characters");
        LocalDate today = LocalDate.ofInstant(clock.instant(), SHOP_ZONE);
        if (date == null || date.isAfter(today) || date.isBefore(today.minusDays(400))) throw ApiException.badRequest("INVALID_DATE", "Date cannot be in the future or older than 400 days");
        if (items == null || items.isEmpty() || items.size() > 100) throw ApiException.badRequest("INVALID_ITEMS", "A purchase needs 1-100 items");
        if (items.stream().map(Item::productId).distinct().count() != items.size()) throw ApiException.badRequest("DUPLICATE_PRODUCT", "A product appears twice");
        BigDecimal total = BigDecimal.ZERO;
        for (Item i : items) {
            if (i.lineCost() == null || i.lineCost().signum() <= 0 || i.lineCost().stripTrailingZeros().scale() > 2 || i.lineCost().compareTo(MAX_LINE) > 0)
                throw ApiException.badRequest("INVALID_COST", "Line cost must be above 0, at most 2 decimals and at most 1,00,00,000");
            total = total.add(i.lineCost());
        }
        total = total.setScale(2);

        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO purchases(id, store_id, type, supplier_id, paid_via, invoice_no, purchase_date, total, recorded_by, created_at) VALUES (:id,:s,:t,:sup,:pv,:inv,:d,:tot,:u,:at)")
                    .param("id", id).param("s", store).param("t", type).param("sup", supplierId).param("pv", paidVia).param("inv", invoiceNo == null ? null : invoiceNo.trim())
                    .param("d", Date.valueOf(date)).param("tot", total).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("INVOICE_EXISTS", "This supplier invoice was already recorded"); }

        for (Item i : items.stream().sorted(Comparator.comparing(Item::productId)).toList()) {          // fixed lock order => no deadlocks
            Quantity q = Quantity.of(i.quantity(), Unit.parse(i.unit()));
            BigDecimal unit = inventory.receiveCosted(store, i.productId(), q, i.lineCost().setScale(2), "purchase", id.toString(), opening ? "opening stock" : "purchase", p.userId());
            jdbc.sql("INSERT INTO purchase_items(id, store_id, purchase_id, product_id, quantity, line_cost, unit_cost) VALUES (:id,:s,:p,:pr,:q,:lc,:uc)")
                    .param("id", UUID.randomUUID()).param("s", store).param("p", id).param("pr", i.productId()).param("q", q.base()).param("lc", i.lineCost().setScale(2)).param("uc", unit).update();
        }
        String credit = switch (paidVia) { case "CASH" -> Accounts.CASH; case "BANK" -> Accounts.BANK; default -> Accounts.EQUITY; };
        ledger.post("purchase", id, "PURCHASE", (opening ? "Opening stock" : "Purchase " + (invoiceNo == null ? "" : invoiceNo.trim())).trim(), p.userId(),
                List.of(LedgerService.Line.dr(Accounts.INVENTORY, total), LedgerService.Line.cr(credit, total)));
        audit.record(p.userId(), p.email(), opening ? "OPENING_STOCK_RECORDED" : "PURCHASE_RECORDED", "purchase", id.toString(), Map.of("total", total, "items", items.size(), "paidVia", paidVia));
        return id;
    }

    @Transactional
    public void voidPurchase(AdminPrincipal p, UUID id, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        UUID store = p.storeId();
        if (jdbc.sql("SELECT id FROM purchases WHERE id=:id AND store_id=:s").param("id", id).param("s", store).query(UUID.class).optional().isEmpty()) throw ApiException.notFound("Purchase");
        try {
            jdbc.sql("INSERT INTO purchase_voids(purchase_id, store_id, reason, voided_by, created_at) VALUES (:id,:s,:r,:u,:at)")
                    .param("id", id).param("s", store).param("r", reason.trim()).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("ALREADY_VOIDED", "Purchase was already voided"); }
        var lines = jdbc.sql("SELECT product_id, quantity, unit_cost FROM purchase_items WHERE purchase_id=:p AND store_id=:s ORDER BY product_id").param("p", id).param("s", store)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getBigDecimal(3)}).list();
        for (Object[] l : lines) inventory.unreceiveCosted(store, (UUID) l[0], (BigDecimal) l[1], (BigDecimal) l[2], id.toString(), p.userId());
        ledger.reverse("purchase", id, "PURCHASE", "purchase", id, "VOID", "Void of purchase", p.userId());
        audit.record(p.userId(), p.email(), "PURCHASE_VOIDED", "purchase", id.toString(), Map.of("reason", reason.trim()));
    }

    @Transactional(readOnly = true)
    public List<PurchaseView> list(UUID store, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql("""
                SELECT p.id, p.type, p.supplier_id, p.paid_via, p.invoice_no, p.purchase_date, p.total, (v.purchase_id IS NOT NULL), p.created_at
                FROM purchases p LEFT JOIN purchase_voids v ON v.purchase_id = p.id AND v.store_id = p.store_id
                WHERE p.store_id=:s ORDER BY p.purchase_date DESC, p.created_at DESC, p.id LIMIT :l OFFSET :o""").param("s", store).param("l", sz).param("o", Math.max(0, page) * sz)
                .query((rs, i) -> new PurchaseView((UUID) rs.getObject(1), rs.getString(2), (UUID) rs.getObject(3), rs.getString(4), rs.getString(5), rs.getDate(6).toLocalDate(),
                        rs.getBigDecimal(7), rs.getBoolean(8), rs.getTimestamp(9).toInstant())).list();
    }
}
