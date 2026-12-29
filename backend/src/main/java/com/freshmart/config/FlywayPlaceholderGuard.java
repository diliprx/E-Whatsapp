package com.freshmart.config;

import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Flyway substitutes placeholders textually. Values come from deployment configuration, so they are validated against a
 * strict allow-list before any migration runs (defence against SQL injection through environment variables).
 */
@Configuration
public class FlywayPlaceholderGuard {
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{1,48}[a-z0-9]$");
    private static final Pattern NAME = Pattern.compile("^[\\p{L}\\p{N} .,&()\\-]{1,200}$");   // letters (any script), digits, space . , & ( ) -

    @Bean
    FlywayConfigurationCustomizer placeholderValidation() {
        return cfg -> {
            Map<String, String> p = cfg.getPlaceholders();
            String slug = p.get("default_store_slug"), name = p.get("default_store_name");
            if (slug == null || !SLUG.matcher(slug).matches())
                throw new IllegalStateException("STORE_SLUG must match " + SLUG.pattern());
            if (name == null || !NAME.matcher(name).matches())
                throw new IllegalStateException("STORE_NAME contains unsupported characters (allowed: letters, digits, space . , & ( ) -)");
        };
    }
}
