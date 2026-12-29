package com.freshmart.finance;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/**
 * Cash and bank reconciliation: compares what the books say with what was actually counted (cash) or shown on the bank statement.
 * Reconciliations are immutable. A variance needs a written explanation and may optionally post an over/short adjustment.
 */
@Service
public class ReconciliationService {
    public record View(UUID id, String account, LocalDate asOf, BigDecimal statementBalance, BigDecimal ledgerBalance, BigDecimal difference, String status, String note,
                       boolean adjustmentPosted, Instant createdAt) {}
    private static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Kolkata");

    private final JdbcClient jdbc;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Clock clock;

    public ReconciliationService(JdbcClient jdbc, LedgerService ledger, AuditService audit, Clock clock) { this.jdbc = jdbc; this.ledger = ledger; this.audit = audit; this.clock = clock; }

    @Transactional
    public View reconcile(AdminPrincipal p, String account, LocalDate asOf, BigDecimal statementBalance, String note, boolean postAdjustment) {
        String code = switch (account == null ? "" : account) { case "CASH" -> Accounts.CASH; case "BANK" -> Accounts.BANK; default -> throw ApiException.badRequest("INVALID_ACCOUNT", "account must be CASH or BANK"); };
        LocalDate today = LocalDate.ofInstant(clock.instant(), SHOP_ZONE);
        if (asOf == null || asOf.isAfter(today) || asOf.isBefore(today.minusDays(400))) throw ApiException.badRequest("INVALID_DATE", "Date cannot be in the future or older than 400 days");
        if (statementBalance == null || statementBalance.signum() < 0 || statementBalance.stripTrailingZeros().scale() > 2) throw ApiException.badRequest("INVALID_BALANCE", "Balance must be 0 or more with at most 2 decimals");
        BigDecimal book = ledger.balance(code, asOf.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant()).setScale(2);
        BigDecimal stmt = statementBalance.setScale(2), diff = stmt.subtract(book);
        boolean matched = diff.signum() == 0;
        if (!matched && (note == null || note.isBlank())) throw ApiException.badRequest("EXPLANATION_REQUIRED", "A difference of " + diff.toPlainString() + " needs a written explanation");
        if (note != null && note.length() > 300) throw ApiException.badRequest("INVALID_NOTE", "Note is too long");
        UUID id = UUID.randomUUID();
        boolean post = postAdjustment && !matched;
        jdbc.sql("""
                INSERT INTO reconciliations(id, store_id, account_code, as_of, statement_balance, ledger_balance, difference, status, note, adjustment_posted, performed_by, created_at)
                VALUES (:id,:s,:a,:d,:sb,:lb,:df,:st,:n,:ap,:u,:at)""")
                .param("id", id).param("s", p.storeId()).param("a", code).param("d", Date.valueOf(asOf)).param("sb", stmt).param("lb", book).param("df", diff)
                .param("st", matched ? "MATCHED" : "VARIANCE").param("n", note == null || note.isBlank() ? null : note.trim()).param("ap", post).param("u", p.userId())
                .param("at", Timestamp.from(clock.instant())).update();
        if (post) {                                    // counted/statement lower than books = shortage (loss); higher = overage
            BigDecimal amt = diff.abs();
            ledger.post("reconciliation", id, "ADJUST", "Reconciliation adjustment " + account, p.userId(), diff.signum() < 0
                    ? List.of(LedgerService.Line.dr(Accounts.OVER_SHORT, amt), LedgerService.Line.cr(code, amt))
                    : List.of(LedgerService.Line.dr(code, amt), LedgerService.Line.cr(Accounts.OVER_SHORT, amt)));
        }
        audit.record(p.userId(), p.email(), matched ? "RECONCILIATION_MATCHED" : "RECONCILIATION_VARIANCE", "reconciliation", id.toString(),
                Map.of("account", account, "difference", diff, "adjustmentPosted", post));
        return list(p.storeId(), 100).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<View> list(UUID store, int limit) {
        return jdbc.sql("SELECT id, account_code, as_of, statement_balance, ledger_balance, difference, status, note, adjustment_posted, created_at FROM reconciliations WHERE store_id=:s ORDER BY created_at DESC LIMIT :l")
                .param("s", store).param("l", Math.max(1, Math.min(limit, 100)))
                .query((rs, i) -> new View((UUID) rs.getObject(1), rs.getString(2).equals("1000") ? "CASH" : "BANK", rs.getDate(3).toLocalDate(), rs.getBigDecimal(4), rs.getBigDecimal(5),
                        rs.getBigDecimal(6), rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getTimestamp(10).toInstant())).list();
    }
}
