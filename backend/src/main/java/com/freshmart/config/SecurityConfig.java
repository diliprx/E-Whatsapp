package com.freshmart.config;

import com.freshmart.audit.SecurityEventService;
import com.freshmart.identity.AdminPrincipal;
import com.freshmart.identity.SessionAuthenticationFilter;
import com.freshmart.identity.SessionService;
import com.freshmart.common.RequestIdFilter;
import com.freshmart.common.AppProperties;
import com.freshmart.security.RateLimiter;
import com.freshmart.store.StoreService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;
import java.util.Map;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /** Argon2id, OWASP-recommended minimum (m=19 MiB, t=2, p=1). Tune upward on production hardware. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new Argon2PasswordEncoder(16, 32, 1, 19456, 2);
    }

    /**
     * Staff authenticate only through {@code AuthService} (DB-backed sessions). Defining this bean stops Spring Boot from
     * auto-creating an in-memory "user" with a generated password that would be printed to the log.
     */
    @Bean
    org.springframework.security.core.userdetails.UserDetailsService noUserDetailsService() {
        return username -> { throw new org.springframework.security.core.userdetails.UsernameNotFoundException("not supported"); };
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, SessionService sessions, StoreService stores, RateLimiter limiter,
                              AppProperties props, SecurityEventService events) throws Exception {
        CookieCsrfTokenRepository csrfRepo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepo.setCookieCustomizer(c -> c.secure(props.security().cookieSecure()).sameSite("Strict").path("/"));

        http
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))   // our own DB-backed sessions
            .csrf(c -> c.csrfTokenRepository(csrfRepo).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                    .ignoringRequestMatchers("/webhooks/whatsapp"))     // authenticated by HMAC signature, not by cookie
            .cors(c -> c.configurationSource(corsSource(props)))
            .httpBasic(b -> b.disable())
            .formLogin(f -> f.disable())
            .logout(l -> l.disable())
            .headers(h -> h
                .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"))
                .frameOptions(f -> f.deny())
                .httpStrictTransportSecurity(s -> s.includeSubDomains(true).maxAgeInSeconds(31536000))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .permissionsPolicyHeader(p -> p.policy("geolocation=(), camera=(), microphone=(), payment=()"))
                .crossOriginResourcePolicy(c -> c.policy(org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy.SAME_ORIGIN)))
            .authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.GET, "/api/v1/auth/csrf").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                .requestMatchers("/webhooks/whatsapp").permitAll()                         // GET challenge + signed POST; the controller verifies
                .requestMatchers("/api/v1/auth/mfa/enroll/**").hasAuthority("PENDING_MFA_ENROLL")
                .requestMatchers("/api/v1/auth/mfa/verify", "/api/v1/auth/otp/send").hasAnyAuthority("PENDING_MFA_VERIFY", "SESSION_ACTIVE")
                .requestMatchers("/api/v1/auth/password").hasAnyAuthority("PENDING_PASSWORD_CHANGE", "SESSION_ACTIVE")
                .requestMatchers("/api/v1/auth/logout").authenticated()
                .requestMatchers("/api/v1/auth/me").hasAuthority("SESSION_ACTIVE")
                .requestMatchers("/api/v1/admin/**").hasAuthority("SESSION_ACTIVE")       // + @PreAuthorize per method
                .requestMatchers("/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                .requestMatchers("/actuator/**").hasAuthority("ACTUATOR_VIEW")
                .requestMatchers("/v3/api-docs/**").hasAuthority("SETTINGS_MANAGE")      // only exists when app.openapi.enabled (dev)
                .anyRequest().denyAll())                                                  // deny by default
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) -> ApiGuardFilter.problem(res, 401, "UNAUTHENTICATED", "Authentication required"))
                .accessDeniedHandler((req, res, ex) -> {
                    var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                    if (auth != null && auth.getPrincipal() instanceof AdminPrincipal p) {
                        try {
                            events.record("ACCESS_DENIED", "WARNING", p.userId(), req.getRemoteAddr(),
                                    Map.of("method", req.getMethod(), "path", req.getRequestURI()));
                        } catch (RuntimeException ignored) { /* never fail the response because logging failed */ }
                    }
                    ApiGuardFilter.problem(res, 403, "FORBIDDEN", "Access denied");
                }));

        http.addFilterBefore(new RequestIdFilter(), org.springframework.security.web.session.DisableEncodeUrlFilter.class);
        http.addFilterBefore(new ApiGuardFilter(limiter, props.security().ipRequestsPerMinute()), BasicAuthenticationFilter.class);
        http.addFilterAfter(new SessionAuthenticationFilter(sessions, stores), BasicAuthenticationFilter.class);
        return http.build();
    }

    private CorsConfigurationSource corsSource(AppProperties props) {
        UrlBasedCorsConfigurationSource src = new UrlBasedCorsConfigurationSource();
        List<String> origins = props.cors().allowedOrigins();
        if (!origins.isEmpty()) {
            CorsConfiguration c = new CorsConfiguration();
            c.setAllowedOrigins(origins);                       // explicit origins only, never "*"
            c.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
            c.setAllowedHeaders(List.of("Content-Type", "X-XSRF-TOKEN", "X-Request-Id"));
            c.setAllowCredentials(true);
            c.setMaxAge(600L);
            src.registerCorsConfiguration("/api/**", c);
        }
        return src;
    }
}
