package com.freshmart.finance;

import com.freshmart.common.ApiException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;

@RestController
@RequestMapping("/api/v1/admin/reports")
public class FinanceController {
    private static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Kolkata");
    private final LedgerService ledger;

    public FinanceController(LedgerService ledger) { this.ledger = ledger; }

    /** Ledger totals per account for [from, to] (shop-local dates, inclusive). Omit both for all time (trial balance). */
    @GetMapping("/ledger")
    @PreAuthorize("hasAuthority('FINANCE_VIEW')")
    public LedgerService.Report ledger(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) throw ApiException.badRequest("INVALID_RANGE", "'to' is before 'from'");
        return ledger.report(from == null ? null : from.atStartOfDay(SHOP_ZONE).toInstant(), to == null ? null : to.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant());
    }
}
