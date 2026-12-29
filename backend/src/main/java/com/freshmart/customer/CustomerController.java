package com.freshmart.customer;

import com.freshmart.identity.AdminPrincipal;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/customers")
public class CustomerController {
    private final CustomerService service;

    public CustomerController(CustomerService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('CUSTOMER_VIEW')")
    public List<CustomerService.CustomerView> list(@AuthenticationPrincipal AdminPrincipal p, @RequestParam(required = false) String phone,
                                                   @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return service.list(p.storeId(), phone, page, size);
    }
}
