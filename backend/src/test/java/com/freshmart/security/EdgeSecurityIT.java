package com.freshmart.security;

import com.freshmart.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EdgeSecurityIT extends IntegrationTest {

    @org.springframework.beans.factory.annotation.Autowired org.springframework.context.ApplicationContext ctx;

    @Test void noDefaultInMemoryUserWithGeneratedPasswordExists() {
        assertThat(ctx.getBeansOfType(org.springframework.security.provisioning.InMemoryUserDetailsManager.class)).isEmpty();
    }

    @Test void healthProbesArePublicButRevealNothing() throws Exception {
        MvcResult r = mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk()).andReturn();
        assertThat(r.getResponse().getContentAsString()).isEqualTo("{\"status\":\"UP\"}");
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
    }

    @Test void everyOtherActuatorEndpointIsClosedToAnonymous() throws Exception {
        for (String p : new String[]{"/actuator", "/actuator/health", "/actuator/metrics", "/actuator/env", "/actuator/beans", "/actuator/heapdump",
                "/actuator/loggers", "/actuator/threaddump", "/actuator/mappings", "/actuator/configprops", "/actuator/info"}) {
            int s = mvc.perform(get(p)).andReturn().getResponse().getStatus();
            assertThat(s).as(p).isIn(401, 403, 404);
        }
    }

    @Test void apiDocsAreNotExposedByDefault() throws Exception {
        assertThat(mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getStatus()).isIn(401, 403, 404);
        assertThat(mvc.perform(get("/swagger-ui/index.html")).andReturn().getResponse().getStatus()).isIn(401, 403, 404);
    }

    @Test void securityHeadersAreSetOnEveryResponse() throws Exception {
        mvc.perform(get("/api/v1/auth/me").secure(true))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("default-src 'none'")))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Strict-Transport-Security", org.hamcrest.Matchers.containsString("max-age=31536000")))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(header().exists("X-Request-Id"));
    }

    @Test void errorsNeverLeakInternals() throws Exception {
        MvcResult bad = mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{not json")).andReturn();
        assertThat(bad.getResponse().getStatus()).isEqualTo(400);
        String body = bad.getResponse().getContentAsString();
        assertThat(body).doesNotContain("Exception").doesNotContain("com.freshmart").doesNotContain("at org.").doesNotContain("jackson");
        MvcResult invalid = mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"\",\"password\":\"super-secret-value\"}")).andReturn();
        assertThat(invalid.getResponse().getContentAsString()).doesNotContain("super-secret-value");
    }

    @Test void oversizedBodiesAreRejectedEarly() throws Exception {
        String big = "{\"email\":\"a@b.co\",\"password\":\"" + "x".repeat(70_000) + "\"}";
        assertThat(mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(big))
                .andReturn().getResponse().getStatus()).isEqualTo(413);
    }

    @Test void unsupportedMethodsAndPathTraversalStayClosed() throws Exception {
        assertThat(mvc.perform(get("/api/v1/auth/login")).andReturn().getResponse().getStatus()).isIn(401, 403, 405);
        assertThat(mvc.perform(get("/api/v1/../actuator/env")).andReturn().getResponse().getStatus()).isIn(400, 401, 403, 404);
    }

    @Test void corsIsClosedByDefault() throws Exception {
        MvcResult r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options("/api/v1/auth/login")
                .header("Origin", "https://evil.example").header("Access-Control-Request-Method", "POST")).andReturn();
        assertThat(r.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
    }
}
