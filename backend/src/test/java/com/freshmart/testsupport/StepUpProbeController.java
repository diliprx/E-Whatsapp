package com.freshmart.testsupport;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** TEST-ONLY endpoint (lives in src/test, never packaged): models the Phase-4 payment-verification guard (permission + fresh MFA). */
@RestController
@RequestMapping("/api/v1/admin/_probe")
public class StepUpProbeController {
    @GetMapping("/payment-verify")
    @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")
    public Map<String, String> verify() { return Map.of("ok", "true"); }
}
