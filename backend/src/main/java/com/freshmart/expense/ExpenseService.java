package com.freshmart.expense;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.finance.Accounts;
import com.freshmart.finance.LedgerService;
import com.freshmart.identity.AdminPrincipal;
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

/** Expenses are immutable. A mistake is corrected by VOIDING it (reversing journal, reason, audit) and recording a new one. */
@Service
public class ExpenseService {
    public record ExpenseView(UUID id, String category, BigDecimal amount, String paidVia, LocalDate expenseDate, String description, String receiptRef, boolean voided, Instant createdAt) {}
    private static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Kolkata");
    private static final Set<String> CATEGORIES = Set.of("RENT", "ELECTRICITY", "SALARY", "TRANSPORT", "PACKAGING", "MAINTENANCE", "MARKETING", "LICENCES", "OTHER");

    private final JdbcClient jdbc;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Clock clock;

    public ExpenseService(JdbcClient jdbc, LedgerService ledger, AuditService audit, Clock clock) { this.jdbc = jdbc; this.ledger = ledger; this.audit = audit; this.clock = clock; }

    @Transactional
    public UUID record(AdminPrincipal p, String category, BigDecimal amount, String paidVia, LocalDate date, String description, String receiptRef) {
        if (!CATEGORIES.contains(category)) throw ApiException.badRequest("INVALID_CATEGORY", "Unknown expense category");
        if (!Set.of("CASH", "BANK").contains(paidVia)) throw ApiException.badRequest("INVALID_PAID_VIA", "paidVia must be CASH or BANK");
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2 || amount.compareTo(new BigDecimal("10000000")) > 0)
            throw ApiException.badRequest("INVALID_AMOUNT", "Amount must be above 0, at most 2 decimals and at most 1,00,00,000");
        LocalDate today = LocalDate.ofInstant(clock.instant(), SHOP_ZONE);
        if (date == null || date.isAfter(today) || date.isBefore(today.minusDays(400))) throw ApiException.badRequest("INVALID_DATE", "Date cannot be in the future or older than 400 days");
        if (description == null || description.isBlank() || description.length() > 200) throw ApiException.badRequest("INVALID_DESCRIPTION", "Description must be 1-200 characters");
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO expenses(id, store_id, category, amount, paid_via, expense_date, description, receipt_ref, recorded_by, created_at) VALUES (:id,:s,:c,:a,:v,:d,:ds,:r,:u,:at)")
                .param("id", id).param("s", p.storeId()).param("c", category).param("a", amount.setScale(2)).param("v", paidVia).param("d", Date.valueOf(date))
                .param("ds", description.trim()).param("r", receiptRef).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).update();
        String asset = paidVia.equals("CASH") ? Accounts.CASH : Accounts.BANK;
        BigDecimal amt = amount.setScale(2);
        ledger.post("expense", id, "EXPENSE", category + ": " + description.trim().substring(0, Math.min(description.trim().length(), 150)), p.userId(),
                List.of(LedgerService.Line.dr(Accounts.EXPENSES, amt), LedgerService.Line.cr(asset, amt)));
        audit.record(p.userId(), p.email(), "EXPENSE_RECORDED", "expense", id.toString(), Map.of("category", category, "amount", amt, "paidVia", paidVia));
        return id;
    }

    @Transactional
    public void voidExpense(AdminPrincipal p, UUID id, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw ApiException.badRequest("REASON_REQUIRED", "A reason (max 300 characters) is required");
        if (jdbc.sql("SELECT count(*) FROM expenses WHERE id=:id AND store_id=:s").param("id", id).param("s", p.storeId()).query(Long.class).single() == 0) throw ApiException.notFound("Expense");
        try {
            jdbc.sql("INSERT INTO expense_voids(expense_id, store_id, reason, voided_by, created_at) VALUES (:id,:s,:r,:u,:at)")
                    .param("id", id).param("s", p.storeId()).param("r", reason.trim()).param("u", p.userId()).param("at", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("ALREADY_VOIDED", "Expense was already voided"); }
        ledger.reverse("expense", id, "EXPENSE", "expense", id, "VOID", "Void of expense", p.userId());
        audit.record(p.userId(), p.email(), "EXPENSE_VOIDED", "expense", id.toString(), Map.of("reason", reason.trim()));
    }

    @Transactional(readOnly = true)
    public List<ExpenseView> list(UUID store, int page, int size) {
        int sz = Math.max(1, Math.min(size, 100));
        return jdbc.sql("""
                SELECT e.id, e.category, e.amount, e.paid_via, e.expense_date, e.description, e.receipt_ref, (v.expense_id IS NOT NULL), e.created_at
                FROM expenses e LEFT JOIN expense_voids v ON v.expense_id = e.id AND v.store_id = e.store_id
                WHERE e.store_id=:s ORDER BY e.expense_date DESC, e.created_at DESC, e.id LIMIT :l OFFSET :o""").param("s", store).param("l", sz).param("o", Math.max(0, page) * sz)
                .query((rs, i) -> new ExpenseView((UUID) rs.getObject(1), rs.getString(2), rs.getBigDecimal(3), rs.getString(4), rs.getDate(5).toLocalDate(), rs.getString(6),
                        rs.getString(7), rs.getBoolean(8), rs.getTimestamp(9).toInstant())).list();
    }
}
