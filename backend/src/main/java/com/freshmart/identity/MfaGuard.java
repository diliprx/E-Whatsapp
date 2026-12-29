package com.freshmart.identity;

import com.freshmart.common.AppProperties;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Step-up check for the most sensitive actions (payment verification, refunds, exports, user admin).
 * Usage: {@code @PreAuthorize("hasAuthority('PAYMENT_VERIFY') and @mfaGuard.recent(authentication)")}.
 */
@Component("mfaGuard")
public class MfaGuard {
    private final AppProperties props;
    private final Clock clock;

    public MfaGuard(AppProperties props, Clock clock) { this.props = props; this.clock = clock; }

    public boolean recent(Authentication auth) {
        if (!(auth instanceof AdminAuthentication a) || a.getPrincipal().mfaVerifiedAt() == null) return false;
        return Duration.between(a.getPrincipal().mfaVerifiedAt(), clock.instant()).compareTo(props.security().mfaRecentWindow()) <= 0;
    }
}
