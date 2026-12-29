package com.freshmart.security;

import com.freshmart.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@TestPropertySource(properties = "app.security.ip-requests-per-minute=5")
class RateLimitIT extends IntegrationTest {
    @Test void authEndpointsAreThrottledPerIpViaRedis() throws Exception {
        int limited = 0;
        for (int i = 0; i < 12; i++) {
            int s = mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"nobody@test.example\",\"password\":\"wrong-password-x\"}")
                    .with(r -> { r.setRemoteAddr("203.0.113.77"); return r; })).andReturn().getResponse().getStatus();
            if (s == 429) limited++;
        }
        assertThat(limited).isGreaterThanOrEqualTo(6);
    }
}
