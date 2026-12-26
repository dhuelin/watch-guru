package com.dhuelin.dev.watchguru.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private static final Instant NOW = Instant.parse("2026-10-22T12:00:30Z");

    private final RateLimitFilter filter = new RateLimitFilter(Clock.fixed(NOW, ZoneOffset.UTC), true);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static void signedInAs(String subject) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256")
                .issuer("https://watch-guru.dev").subject(subject).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, java.util.List.of()));
    }

    private int send(String method, String uri, String remoteAddr, AtomicInteger passed) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRemoteAddr(remoteAddr);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> passed.incrementAndGet());
        return response.getStatus();
    }

    @Test
    @DisplayName("an import preview loop is cut off after five a minute, with a Retry-After")
    void previewIsBudgeted() throws Exception {
        signedInAs("u-1");
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            assertThat(send("POST", "/api/v1/me/imports/preview", "10.0.0.1", passed)).isEqualTo(200);
        }

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/me/imports/preview");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> passed.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("30");
        assertThat(passed).hasValue(5);
    }

    @Test
    @DisplayName("one user's budget is not another's")
    void budgetIsPerUser() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        signedInAs("u-1");
        for (int i = 0; i < 6; i++) {
            send("POST", "/api/v1/me/imports/preview", "10.0.0.1", passed);
        }
        signedInAs("u-2");

        assertThat(send("POST", "/api/v1/me/imports/preview", "10.0.0.1", passed)).isEqualTo(200);
    }

    @Test
    @DisplayName("sign-in carries no token, so it is budgeted by address")
    void signInIsBudgetedByAddress() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 20; i++) {
            send("POST", "/api/v1/auth/session", "203.0.113.9", passed);
        }

        assertThat(send("POST", "/api/v1/auth/session", "203.0.113.9", passed)).isEqualTo(429);
        assertThat(send("POST", "/api/v1/auth/session", "203.0.113.10", passed)).isEqualTo(200);
    }

    private int viaProxy(String uri, String client, AtomicInteger passed) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        // What the container sees behind the platform's proxy: one address
        // for everybody, the app's own.
        request.setRemoteAddr("66.241.124.10");
        request.addHeader("X-Forwarded-For", client + ", 66.241.124.10");
        request.addHeader("Fly-Client-IP", client);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> passed.incrementAndGet());
        return response.getStatus();
    }

    @Test
    @DisplayName("behind the proxy each client has its own budget, by the address the proxy reports")
    void clientsBehindTheProxyAreBudgetedApart() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 20; i++) {
            assertThat(viaProxy("/api/v1/auth/session", "203.0.113.9", passed)).isEqualTo(200);
        }

        assertThat(viaProxy("/api/v1/auth/session", "203.0.113.9", passed)).isEqualTo(429);
        // One client's loop is not everybody's lockout.
        assertThat(viaProxy("/api/v1/auth/session", "198.51.100.7", passed)).isEqualTo(200);
        // One household's IPv6 addresses are one caller.
        for (int i = 0; i < 20; i++) {
            viaProxy("/api/v1/auth/session", "2001:db8:1:2::" + (i + 1), passed);
        }
        assertThat(viaProxy("/api/v1/auth/session", "2001:db8:1:2::ffff", passed)).isEqualTo(429);
        assertThat(viaProxy("/api/v1/auth/session", "2001:db8:1:3::1", passed)).isEqualTo(200);
    }

    @Test
    @DisplayName("a header that is not an address is ignored, and so is any header when none is configured")
    void oddClientHeaderFallsBack() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 20; i++) {
            viaProxy("/api/v1/auth/session", "not-an-address-" + i, passed);
        }
        assertThat(viaProxy("/api/v1/auth/session", "not-an-address", passed)).isEqualTo(429);

        RateLimitFilter noHeader = new RateLimitFilter(Clock.fixed(NOW, ZoneOffset.UTC), true, "", "");
        AtomicInteger direct = new AtomicInteger();
        for (int i = 0; i < 21; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/session");
            request.setRemoteAddr("192.0.2.1");
            request.addHeader("Fly-Client-IP", "203.0.113." + i);
            noHeader.doFilter(request, new MockHttpServletResponse(), (req, res) -> direct.incrementAndGet());
        }
        assertThat(direct).hasValue(20);
    }

    @Test
    @DisplayName("renewing a session does not draw on the sign-in budget, and asking for a code has a small one")
    void sessionAndMailBudgetsAreSeparate() throws Exception {
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 20; i++) {
            send("POST", "/api/v1/auth/session", "203.0.113.9", passed);
        }
        assertThat(send("POST", "/api/v1/auth/session", "203.0.113.9", passed)).isEqualTo(429);
        assertThat(send("POST", "/api/v1/auth/refresh", "203.0.113.9", passed)).isEqualTo(200);
        assertThat(send("POST", "/api/v1/auth/logout", "203.0.113.9", passed)).isEqualTo(200);

        assertThat(RateLimitFilter.ruleFor("POST", "/api/v1/auth/password/sign-up").perMinute()).isEqualTo(5);
        assertThat(RateLimitFilter.ruleFor("POST", "/api/v1/auth/password/reset").name()).isEqualTo("auth-mail");
        assertThat(RateLimitFilter.ruleFor("POST", "/api/v1/auth/password/reset/confirm").name()).isEqualTo("auth");
        assertThat(RateLimitFilter.ruleFor("POST", "/api/v1/auth/password/verify").name()).isEqualTo("auth");
        assertThat(RateLimitFilter.ruleFor("POST", "/api/v1/auth/password/session").name()).isEqualTo("auth");
    }

    @Test
    @DisplayName("health checks are never counted")
    void actuatorIsNotLimited() {
        assertThat(RateLimitFilter.ruleFor("GET", "/actuator/health")).isNull();
        assertThat(RateLimitFilter.ruleFor("GET", "/api/v1/titles/search").name()).isEqualTo("search");
        assertThat(RateLimitFilter.ruleFor("GET", "/api/v1/me/watchlist").name()).isEqualTo("api");
    }

    private static final String WEB_KEY = "k".repeat(40);

    private int fromWorker(RateLimitFilter withKey, String key, String visitor, AtomicInteger passed) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/public/profiles/someone");
        request.setRemoteAddr("104.16.0.1");
        if (key != null) {
            request.addHeader("X-Watch-Guru-Web-Key", key);
        }
        request.addHeader("X-Watch-Guru-Web-Client", visitor);
        MockHttpServletResponse response = new MockHttpServletResponse();
        withKey.doFilter(request, response, (req, res) -> passed.incrementAndGet());
        return response.getStatus();
    }

    @Test
    @DisplayName("public pages via the Worker are budgeted per visitor it names, only with its key")
    void workerVisitorsAreBudgetedApart() throws Exception {
        RateLimitFilter withKey = new RateLimitFilter(Clock.fixed(NOW, ZoneOffset.UTC), true, WEB_KEY);
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 60; i++) {
            fromWorker(withKey, WEB_KEY, "198.51.100.1", passed);
        }
        assertThat(fromWorker(withKey, WEB_KEY, "198.51.100.1", passed)).isEqualTo(429);
        // Another visitor behind the same Cloudflare address still gets in.
        assertThat(fromWorker(withKey, WEB_KEY, "198.51.100.2", passed)).isEqualTo(200);

        // Without the key (or with a wrong one) the visitor header is ignored:
        // the caller is its own address, whose budget is separate from the
        // Worker's visitors and runs out the same way.
        AtomicInteger direct = new AtomicInteger();
        for (int i = 0; i < 60; i++) {
            fromWorker(withKey, i % 2 == 0 ? null : "wrong", "203.0.113." + i, direct);
        }
        assertThat(fromWorker(withKey, null, "203.0.113.200", direct)).isEqualTo(429);
        assertThat(direct).hasValue(60);
    }

    @Test
    @DisplayName("a short or missing web key is treated as unset")
    void shortWebKeyIsIgnored() throws Exception {
        RateLimitFilter shortKey = new RateLimitFilter(Clock.fixed(NOW, ZoneOffset.UTC), true, "short");
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 60; i++) {
            fromWorker(shortKey, "short", "198.51.100." + i, passed);
        }
        assertThat(fromWorker(shortKey, "short", "198.51.100.250", passed)).isEqualTo(429);
    }

    @Test
    @DisplayName("IPv6 visitors share one budget per /64; names and junk are never looked up")
    void ipv6VisitorsAreKeyedByPrefix() {
        assertThat(RateLimitFilter.visitorKey("2001:db8:1:2::1"))
                .isEqualTo(RateLimitFilter.visitorKey("2001:db8:1:2:ffff::9"))
                .isNotEqualTo(RateLimitFilter.visitorKey("2001:db8:1:3::1"));
        assertThat(RateLimitFilter.visitorKey("198.51.100.7")).isEqualTo("198.51.100.7");
        assertThat(RateLimitFilter.visitorKey("example.com")).isNull();
        assertThat(RateLimitFilter.visitorKey("cafe.de")).isNull();
        assertThat(RateLimitFilter.visitorKey("ab")).isNull();
        assertThat(RateLimitFilter.visitorKey("")).isNull();
    }
}
