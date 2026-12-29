package com.freshmart.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import com.freshmart.security.RateLimiter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/** Rejects oversized bodies and throttles unauthenticated auth endpoints per client IP before any credential work happens. */
public class ApiGuardFilter extends OncePerRequestFilter {
    private static final long MAX_BODY = 64 * 1024;
    private final RateLimiter limiter;
    private final int perMinute;

    public ApiGuardFilter(RateLimiter limiter, int perMinute) {
        this.limiter = limiter;
        this.perMinute = perMinute;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (req.getContentLengthLong() > MAX_BODY) {
            problem(res, 413, "PAYLOAD_TOO_LARGE", "Request body too large");
            return;
        }
        if ("POST".equals(req.getMethod()) && req.getRequestURI().startsWith("/api/v1/auth/")
                && !limiter.tryAcquire("auth:" + req.getRemoteAddr(), perMinute, Duration.ofMinutes(1))) {
            res.setHeader("Retry-After", "60");
            problem(res, 429, "RATE_LIMITED", "Too many requests");
            return;
        }
        chain.doFilter(req, res);
    }

    static void problem(HttpServletResponse res, int status, String code, String detail) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.getWriter().write("{\"status\":" + status + ",\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"}");
    }
}
