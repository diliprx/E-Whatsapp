package com.freshmart.search;

import com.freshmart.audit.AuditService;
import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/search")
public class SearchAdminController {
    private final SearchService search;
    private final SearchIndexService index;
    private final AuditService audit;

    public SearchAdminController(SearchService search, SearchIndexService index, AuditService audit) { this.search = search; this.index = index; this.audit = audit; }

    /** Staff preview of what a customer query would find (does not log a miss). */
    @GetMapping
    @PreAuthorize("hasAuthority('PRODUCT_VIEW')")
    public List<SearchService.Hit> preview(@AuthenticationPrincipal AdminPrincipal p, @RequestParam String q) {
        if (q.length() > 80) throw ApiException.badRequest("QUERY_TOO_LONG", "Query is too long");
        return search.search(p.storeId(), q, 10);
    }

    @GetMapping("/misses")
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public List<SearchService.Miss> misses(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(defaultValue = "false") boolean includeResolved) { return search.misses(p.storeId(), includeResolved, 100); }

    @PostMapping("/misses/{id}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public void resolve(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        if (!search.resolveMiss(p.storeId(), id, p.userId())) throw ApiException.notFound("Search miss");
    }

    @PostMapping("/reindex")
    @PreAuthorize("hasAuthority('PRODUCT_MANAGE')")
    public Map<String, Integer> reindex(@AuthenticationPrincipal AdminPrincipal p) {
        int n = index.reindexAll(p.storeId());
        audit.record(p.userId(), p.email(), "SEARCH_REINDEXED", "search", "all", Map.of("products", n));
        return Map.of("indexed", n);
    }
}
