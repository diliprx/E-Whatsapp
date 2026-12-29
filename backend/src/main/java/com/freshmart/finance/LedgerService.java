package com.freshmart.finance;

import com.freshmart.common.ApiException;
import com.freshmart.store.StoreContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Double-entry ledger. Journals are append-only, balanced (checked here AND by a deferred DB constraint at commit) and keyed by
 * (refType, refId, kind) so one business event can post only once. Corrections are reversing journals, never edits.
 */
@Service
public class LedgerService {
    public record Line(String account, BigDecimal debit, BigDecimal credit) {
        public static Line dr(String account, BigDecimal amount) { return new Line(account, amount, BigDecimal.ZERO); }
        public static Line cr(String account, BigDecimal amount) { return new Line(account, BigDecimal.ZERO, amount); }
    }
    public record AccountTotal(String code, String name, String type, BigDecimal debit, BigDecimal credit) {}
    public record Report(List<AccountTotal> accounts, BigDecimal totalDebit, BigDecimal totalCredit, boolean balanced) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    public LedgerService(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    @Transactional
    public UUID post(String refType, UUID refId, String kind, String description, UUID actor, List<Line> lines) {
        UUID store = StoreContext.require();
        List<Line> nonZero = lines.stream().filter(l -> l.debit().signum() > 0 || l.credit().signum() > 0).toList();
        BigDecimal d = nonZero.stream().map(Line::debit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal c = nonZero.stream().map(Line::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (nonZero.size() < 2 || d.compareTo(c) != 0 || d.signum() == 0) throw new IllegalStateException("Unbalanced journal " + refType + "/" + kind + ": " + d + " vs " + c);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("INSERT INTO ledger_journals(id, store_id, ref_type, ref_id, kind, description, posted_by, posted_at) VALUES (:id,:s,:rt,:ri,:k,:d,:by,:at)")
                    .param("id", id).param("s", store).param("rt", refType).param("ri", refId).param("k", kind).param("d", description).param("by", actor)
                    .param("at", Timestamp.from(clock.instant())).update();
        } catch (DuplicateKeyException e) { throw ApiException.conflict("ALREADY_POSTED", "This event was already recorded in the ledger"); }
        for (Line l : nonZero)
            jdbc.sql("INSERT INTO ledger_lines(id, store_id, journal_id, account_code, debit, credit) VALUES (:id,:s,:j,:a,:d,:c)")
                    .param("id", UUID.randomUUID()).param("s", store).param("j", id).param("a", l.account()).param("d", l.debit()).param("c", l.credit()).update();
        return id;
    }

    /** Posts the mirror image of an earlier journal (debits and credits swapped). */
    @Transactional
    public UUID reverse(String origRefType, UUID origRefId, String origKind, String refType, UUID refId, String kind, String description, UUID actor) {
        UUID store = StoreContext.require();
        UUID orig = jdbc.sql("SELECT id FROM ledger_journals WHERE store_id=:s AND ref_type=:rt AND ref_id=:ri AND kind=:k")
                .param("s", store).param("rt", origRefType).param("ri", origRefId).param("k", origKind).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.conflict("NOTHING_TO_REVERSE", "No ledger entry exists for this event"));
        List<Line> lines = jdbc.sql("SELECT account_code, debit, credit FROM ledger_lines WHERE store_id=:s AND journal_id=:j ORDER BY id").param("s", store).param("j", orig)
                .query((rs, i) -> new Line(rs.getString(1), rs.getBigDecimal(3), rs.getBigDecimal(2))).list();      // swapped
        return post(refType, refId, kind, description, actor, lines);
    }

    /** Totals per account for journals posted in [from, to). Null bounds mean unbounded. */
    @Transactional(readOnly = true)
    public Report report(Instant from, Instant to) {
        UUID store = StoreContext.require();
        List<AccountTotal> rows = jdbc.sql("""
                SELECT a.code, a.name, a.type, coalesce(sum(l.debit),0), coalesce(sum(l.credit),0)
                FROM ledger_accounts a
                LEFT JOIN (SELECT ll.account_code, ll.debit, ll.credit FROM ledger_lines ll JOIN ledger_journals j ON j.id = ll.journal_id AND j.store_id = ll.store_id
                           WHERE ll.store_id=:s AND (CAST(:f AS timestamptz) IS NULL OR j.posted_at >= :f) AND (CAST(:t AS timestamptz) IS NULL OR j.posted_at < :t)) l
                  ON l.account_code = a.code
                GROUP BY a.code, a.name, a.type ORDER BY a.code""")
                .param("s", store).param("f", from == null ? null : Timestamp.from(from)).param("t", to == null ? null : Timestamp.from(to))
                .query((rs, i) -> new AccountTotal(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list();
        BigDecimal d = rows.stream().map(AccountTotal::debit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal c = rows.stream().map(AccountTotal::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Report(rows, d, c, d.compareTo(c) == 0);
    }

    @Transactional(readOnly = true)
    public boolean exists(String refType, UUID refId, String kind) {
        return jdbc.sql("SELECT count(*) FROM ledger_journals WHERE store_id=:s AND ref_type=:rt AND ref_id=:ri AND kind=:k")
                .param("s", StoreContext.require()).param("rt", refType).param("ri", refId).param("k", kind).query(Long.class).single() > 0;
    }

    /** Debit minus credit of one account for journals posted before {@code toExclusive} (null = now). */
    @Transactional(readOnly = true)
    public BigDecimal balance(String account, Instant toExclusive) {
        return jdbc.sql("""
                SELECT coalesce(sum(l.debit - l.credit), 0) FROM ledger_lines l JOIN ledger_journals j ON j.id = l.journal_id AND j.store_id = l.store_id
                WHERE l.store_id=:s AND l.account_code=:a AND (CAST(:t AS timestamptz) IS NULL OR j.posted_at < :t)""")
                .param("s", StoreContext.require()).param("a", account).param("t", toExclusive == null ? null : Timestamp.from(toExclusive)).query(BigDecimal.class).single();
    }
}
