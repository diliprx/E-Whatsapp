package com.freshmart.support;

import com.freshmart.security.TotpService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Thin HTTP helper for the integration tests. */
public class Api {
    private final MockMvc mvc;
    private final MutableClock clock;
    private final TotpService totp;

    public Api(MockMvc mvc, MutableClock clock, TotpService totp) { this.mvc = mvc; this.clock = clock; this.totp = totp; }

    public ResultActions get(String path, String cookie) throws Exception { return mvc.perform(withCookie(MockMvcRequestBuilders.get(path), cookie)); }

    public ResultActions get(String template, String cookie, Object... vars) throws Exception { return mvc.perform(withCookie(MockMvcRequestBuilders.get(template, vars), cookie)); }

    public ResultActions post(String path, String cookie, String json) throws Exception {
        return mvc.perform(withCookie(MockMvcRequestBuilders.post(path), cookie).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    public ResultActions put(String path, String cookie, String json) throws Exception {
        return mvc.perform(withCookie(MockMvcRequestBuilders.put(path), cookie).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    public ResultActions delete(String path, String cookie) throws Exception {
        return mvc.perform(withCookie(MockMvcRequestBuilders.delete(path), cookie).with(csrf()));
    }

    public ResultActions login(String email, String password) throws Exception {
        return post("/api/v1/auth/login", null, "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
    }

    public static String cookieOf(MvcResult r) {
        List<String> headers = r.getResponse().getHeaders("Set-Cookie");
        for (String h : headers) if (h.startsWith("FM_SESSION=")) return h.substring("FM_SESSION=".length(), h.indexOf(';') < 0 ? h.length() : h.indexOf(';'));
        return null;
    }

    public static String json(MvcResult r, String path) throws Exception {
        Object v = JsonPath.read(r.getResponse().getContentAsString(), path);
        return String.valueOf(v);
    }

    public String currentCode(String secret) { return totp.codeAt(secret, clock.instant().getEpochSecond()); }

    /** Full interactive login for an account that already has MFA enrolled (or needs none). Returns the ACTIVE session cookie. */
    public String fullLogin(TestUsers.Account a) throws Exception {
        MvcResult r = login(a.email(), a.password()).andReturn();
        String cookie = cookieOf(r);
        String state = json(r, "$.state");
        if (state.equals("PENDING_MFA_VERIFY")) {
            MvcResult v = post("/api/v1/auth/mfa/verify", cookie, "{\"code\":\"" + currentCode(a.mfaSecret()) + "\"}").andReturn();
            if (v.getResponse().getStatus() != 200) throw new IllegalStateException("MFA verify failed: " + v.getResponse().getStatus());
            cookie = cookieOf(v);
            clock.advance(Duration.ofSeconds(35));       // next TOTP step so later logins are not seen as replays
        } else if (!state.equals("ACTIVE")) {
            throw new IllegalStateException("Unexpected login state " + state);
        }
        return cookie;
    }

    private static MockHttpServletRequestBuilder withCookie(MockHttpServletRequestBuilder b, String cookie) {
        return cookie == null ? b : b.cookie(new Cookie("FM_SESSION", cookie));
    }
}
