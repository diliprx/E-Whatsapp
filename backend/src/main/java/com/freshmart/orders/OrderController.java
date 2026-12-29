package com.freshmart.orders;

import com.freshmart.common.ApiException;
import com.freshmart.identity.AdminPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin")
public class OrderController {
    public record StatusRequest(@NotBlank String to, @Size(max = 300) String note) {}
    public record AssignRequest(@NotNull UUID userId) {}
    public record CancelRequest(@NotBlank @Size(max = 300) String reason) {}
    private final OrderService orders;

    public OrderController(OrderService orders) { this.orders = orders; }

    @GetMapping("/orders")
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public List<OrderService.Summary> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(required = false) String status,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return orders.list(p.storeId(), status == null ? null : parse(status), null, page, size);
    }

    @GetMapping("/orders/{id}")
    @PreAuthorize("hasAuthority('ORDER_VIEW')")
    public OrderService.OrderView get(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) { return orders.get(p.storeId(), id); }

    @PostMapping("/orders/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ORDER_MANAGE')")
    public void status(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody StatusRequest r) { orders.advance(p, id, parse(r.to())); }

    @PostMapping("/orders/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ORDER_MANAGE')")
    public void cancel(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody CancelRequest r) { orders.cancel(p, id, r.reason()); }

    @PostMapping("/orders/{id}/assign")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ORDER_ASSIGN_DELIVERY')")
    public void assign(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody AssignRequest r) { orders.assign(p, id, r.userId()); }

    @GetMapping("/deliveries/mine")
    @PreAuthorize("hasAuthority('DELIVERY_VIEW_ASSIGNED')")
    public List<OrderService.Summary> mine(@AuthenticationPrincipal AdminPrincipal p) { return orders.list(p.storeId(), null, p.userId(), 0, 100); }

    @GetMapping("/deliveries/{id}")
    @PreAuthorize("hasAuthority('DELIVERY_VIEW_ASSIGNED')")
    public OrderService.OrderView mineDetail(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id) {
        var o = orders.get(p.storeId(), id);
        if (!p.userId().equals(o.assignedTo())) throw ApiException.notFound("Order");
        return o;
    }

    @PostMapping("/deliveries/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('DELIVERY_UPDATE_ASSIGNED')")
    public void deliveryStatus(@AuthenticationPrincipal AdminPrincipal p, @PathVariable UUID id, @Valid @RequestBody StatusRequest r) { orders.deliveryUpdate(p, id, parse(r.to()), r.note()); }

    private static OrderStatus parse(String s) {
        try { return OrderStatus.valueOf(s); } catch (IllegalArgumentException e) { throw ApiException.badRequest("INVALID_STATUS", "Unknown order status"); }
    }
}
