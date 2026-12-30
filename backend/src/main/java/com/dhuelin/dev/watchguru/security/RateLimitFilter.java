package com.dhuelin.dev.watchguru.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-caller request budgets.
 *
 * <p>Not about passwords -- there are none, and every token here is 256 bits.
 * It is about the endpoints that spend something shared: search, trending and
 * import previews each cost TMDB calls on the service's one API key, and one
 * account looping any of them would collect the 429s that then open the
 * circuit breaker for everybody. Sign-in and the webhooks are unauthenticated
 * to the filter chain, so they are budgeted by address instead.
 *
 * <p>Fixed one-minute windows, in memory, per instance. Coarse on purpose: the
 * point is to make a loop expensive, not to meter honest use, and the limits
 * sit well above what either app does on its busiest screen. Behind several
 * replicas each one counts separately, which loosens the limit without
 * breaking anything.
 *
 * <p>Ordered just inside Spring Security's filter chain, so a bearer token has
 * already been verified and the caller can be keyed by who they are rather
 * than by an address a phone changes every time it moves between networks.
 */
@Component
@Order(RateLimitFilter.ORDER)
public class RateLimitFilter extends OncePerRequestFilter {

    /**
     * One after Spring Security's own filter, which Spring Boot registers at
     * -100 ({@code SecurityProperties.DEFAULT_FILTER_ORDER}).
     */
    static final int ORDER = -99;

    private static final Duration WINDOW = Duration.ofMinutes(1);

    /** First match wins, so the specific rules come before the catch-all. */
    private static final List<Rule> RULES = List.of(
            // Keeping a session alive has its own budget, apart from signing
            // in: every device renews four times an hour, and a household or
            // an office shares one address.
            new Rule("auth-session", HttpMethod.POST, "/api/v1/auth/refresh", 60),
            new Rule("auth-session", HttpMethod.POST, "/api/v1/auth/logout", 60),
            // The two routes that send a mail. A person asks for a code once
            // or twice, so these also have an hour's and a day's budget
            // (mailBudgets). The confirm route shares the sign-in budget, and
            // is listed first because its path starts the same.
            new Rule("auth", HttpMethod.POST, "/api/v1/auth/password/reset/confirm", 20),
            new Rule("auth-mail", HttpMethod.POST, "/api/v1/auth/password/sign-up", 5),
            new Rule("auth-mail", HttpMethod.POST, "/api/v1/auth/password/reset", 5),
            new Rule("auth", HttpMethod.POST, "/api/v1/auth/", 20),
            new Rule("webhook", HttpMethod.POST, "/api/v1/webhooks/", 120),
            // The next batch of a file already here (docs/IMPORT.md, "Big
            // files"). A batch whose lookups are answered at once is done in
            // a second, and a long history takes many; the two turns there
            // are for everybody bound it as well.
            new Rule("import-continue", HttpMethod.POST, "/api/v1/me/imports/preview/", 20),
            // The pages of a preview, up to a megabyte or so each: the longest
            // history has 75.
            new Rule("import-rows", HttpMethod.GET, "/api/v1/me/imports/preview/", 150),
            new Rule("import-preview", HttpMethod.POST, "/api/v1/me/imports/preview", 5),
            new Rule("search", HttpMethod.GET, "/api/v1/titles/search", 60),
            new Rule("trending", HttpMethod.GET, "/api/v1/titles/trending", 60),
            new Rule("title-import", HttpMethod.POST, "/api/v1/titles/import", 60),
            // Search-as-you-type, and the profiles it leads to. Generous for a
            // person, tight for a script walking every handle.
            new Rule("social-lookup", HttpMethod.GET, "/api/v1/social/users", 120),
            // The handle hint while typing: one check per pause, so a person
            // stays far below this; a script probing handles does not.
            new Rule("social-handle", HttpMethod.GET, "/api/v1/social/handles/", 60),
            // Follow, block and profile edits: a person taps these, a bot
            // following thousands of accounts loops them.
            new Rule("social-write", HttpMethod.PUT, "/api/v1/social/", 60),
            // Every deck asks TMDB for a dozen lists, and every Seen or Want
            // swipe imports a title, so neither may ride on the catch-all.
            new Rule("taste-deck", HttpMethod.GET, "/api/v1/me/taste/deck", 30),
            new Rule("taste-swipe", HttpMethod.POST, "/api/v1/me/taste/swipes", 120),
            // A country nobody asked for yet costs two TMDB requests (#537),
            // and the region is the caller's to change.
            new Rule("my-services", HttpMethod.GET, "/api/v1/me/streaming-services", 30),
            // Public web profiles (#258): the page's Worker caches each one,
            // so a visitor rarely reaches this at all; a script walking
            // handles does. Keyed by the visitor the Worker vouches for (see
            // callerKey), since all of its requests share Cloudflare's
            // addresses.
            new Rule("public-profile", HttpMethod.GET, "/api/v1/public/", 60),
            new Rule("api", null, "/api/", 600));

    /** Sent by the web page's Worker, which fronts the public endpoints. */
    static final String WEB_KEY_HEADER = "X-Watch-Guru-Web-Key";
    /** The visitor's address as Cloudflare saw it, believed only with the key. */
    static final String WEB_CLIENT_HEADER = "X-Watch-Guru-Web-Client";
    private static final String PUBLIC_PREFIX = "/api/v1/public/";
    /** The rule whose callers also have budgets over an hour and a day. */
    private static final String MAIL_RULE = "auth-mail";
    static final int DEFAULT_MAIL_PER_HOUR = 10;
    static final int DEFAULT_MAIL_PER_DAY = 30;

    private final Clock clock;
    private final boolean enabled;
    private final byte[] webKey;
    /** The header the platform's proxy puts the client's address in, or null. */
    private final String clientHeader;
    private final Cache<String, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(WINDOW.multipliedBy(2))
            .maximumSize(100_000)
            .build();
    /** What one caller may ask of the mail routes in an hour and in a day. */
    private final List<Budget> mailBudgets;
    private final Cache<String, AtomicInteger> longCounters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofDays(2))
            .maximumSize(100_000)
            .build();

    @Autowired
    public RateLimitFilter(ObjectProvider<Clock> clock,
                           @Value("${watch-guru.rate-limit.enabled:true}") boolean enabled,
                           @Value("${watch-guru.web.key:}") String webKey,
                           @Value("${watch-guru.rate-limit.client-header:}") String clientHeader,
                           @Value("${watch-guru.rate-limit.mail-per-hour:10}") int mailPerHour,
                           @Value("${watch-guru.rate-limit.mail-per-day:30}") int mailPerDay) {
        // Optional because web-layer test slices load filters without the
        // application's configuration classes.
        this(clock.getIfAvailable(Clock::systemUTC), enabled, webKey, clientHeader, mailPerHour, mailPerDay);
    }

    RateLimitFilter(Clock clock, boolean enabled) {
        this(clock, enabled, "");
    }

    RateLimitFilter(Clock clock, boolean enabled, String webKey) {
        this(clock, enabled, webKey, "");
    }

    RateLimitFilter(Clock clock, boolean enabled, String webKey, String clientHeader) {
        this(clock, enabled, webKey, clientHeader, DEFAULT_MAIL_PER_HOUR, DEFAULT_MAIL_PER_DAY);
    }

    RateLimitFilter(Clock clock, boolean enabled, String webKey, String clientHeader,
                    int mailPerHour, int mailPerDay) {
        if (mailPerHour < 1 || mailPerDay < 1) {
            throw new IllegalArgumentException(
                    "watch-guru.rate-limit.mail-per-hour and mail-per-day must be at least 1");
        }
        this.mailBudgets = List.of(
                new Budget(Duration.ofHours(1), mailPerHour), new Budget(Duration.ofDays(1), mailPerDay));
        this.clock = clock;
        this.enabled = enabled;
        // Shorter than 32 characters counts as unset: a guessable key would
        // let anyone pick their own budget.
        this.webKey = webKey == null || webKey.length() < 32 ? null : webKey.getBytes(StandardCharsets.UTF_8);
        this.clientHeader = clientHeader == null || clientHeader.isBlank() ? null : clientHeader.strip();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = pathOf(request);
        Rule rule = ruleFor(request.getMethod(), path);
        if (rule == null) {
            chain.doFilter(request, response);
            return;
        }

        long nowMillis = clock.millis();
        String caller = callerKey(request, path);
        if (isOver(counters, rule.name(), caller, WINDOW, rule.perMinute(), nowMillis, response)) {
            return;
        }
        if (MAIL_RULE.equals(rule.name())) {
            for (Budget budget : mailBudgets) {
                if (isOver(longCounters, rule.name(), caller, budget.window(), budget.limit(), nowMillis, response)) {
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    /** Counts this request in the caller's window, and answers 429 when that is one too many. */
    private static boolean isOver(Cache<String, AtomicInteger> counters, String rule, String caller,
                                  Duration length, int limit, long nowMillis,
                                  HttpServletResponse response) throws IOException {
        long window = nowMillis / length.toMillis();
        String key = rule + "|" + caller + "|" + length.toMillis() + "|" + window;
        if (counters.get(key, k -> new AtomicInteger()).incrementAndGet() <= limit) {
            return false;
        }
        long retryAfter = Math.max(1, ((window + 1) * length.toMillis() - nowMillis + 999) / 1000);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(retryAfter));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("""
                {"type":"about:blank","title":"Too Many Requests","status":429,\
                "detail":"Too many requests. Please wait a moment and try again."}""");
        return true;
    }

    /**
     * The path as routing reads it: decoded once. The rules are matched on
     * this, so a path means the same here as it does to the controllers.
     */
    private static String pathOf(HttpServletRequest request) {
        String raw = request.getRequestURI();
        try {
            return UriUtils.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    static Rule ruleFor(String method, String path) {
        for (Rule rule : RULES) {
            if ((rule.method() == null || rule.method().matches(method)) && path.startsWith(rule.pathPrefix())) {
                return rule;
            }
        }
        return null;
    }

    /**
     * The verified token's subject when there is one, the client address
     * otherwise.
     *
     * <p>The address is read from the header named by
     * {@code watch-guru.rate-limit.client-header}, which the hosting proxy
     * sets ({@code Fly-Client-IP} on Fly, set in {@code fly.toml}). Name one
     * only where a proxy in front sets it on every request; elsewhere a
     * caller could send it. Without the header the connection's address is
     * used.
     *
     * <p>The public web pages are fetched by their Worker, so every visitor
     * arrives from Cloudflare's addresses. When the request carries the
     * Worker's key, the visitor address it names is used instead; without the
     * key that header is ignored, so nobody else can choose their own budget.
     */
    private String callerKey(HttpServletRequest request, String path) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt && auth.isAuthenticated()) {
            return "u:" + CurrentUserService.namespacedSubject(jwt.getToken());
        }
        if (webKey != null && path.startsWith(PUBLIC_PREFIX)) {
            String key = request.getHeader(WEB_KEY_HEADER);
            String client = request.getHeader(WEB_CLIENT_HEADER);
            if (key != null && client != null && !client.isBlank() && client.length() <= 64
                    && MessageDigest.isEqual(webKey, key.getBytes(StandardCharsets.UTF_8))) {
                String visitor = visitorKey(client.strip());
                if (visitor != null) {
                    return "web:" + visitor;
                }
            }
        }
        return clientKey(request, clientHeader);
    }

    /**
     * The client address of a request: from the header the hosting proxy
     * sets, when one is named, and the connection's address otherwise.
     *
     * @param clientHeader the header's name, or null
     */
    static String clientKey(HttpServletRequest request, String clientHeader) {
        if (clientHeader != null) {
            String client = request.getHeader(clientHeader);
            if (client != null && !client.isBlank() && client.length() <= 64) {
                String address = visitorKey(client.strip());
                if (address != null) {
                    return "ip:" + address;
                }
            }
        }
        String connection = request.getRemoteAddr();
        String address = connection == null ? null : visitorKey(connection);
        return "ip:" + (address == null ? connection : address);
    }

    /**
     * An IPv4 address as is; an IPv6 one by its /64, the block one household
     * or server usually gets, so walking its addresses buys no extra budget.
     * Null for anything that is not an address literal. Parsed as a literal
     * only, so no text from a header is ever looked up as a name.
     */
    static String visitorKey(String client) {
        try {
            java.net.InetAddress address = java.net.InetAddress.ofLiteral(client);
            byte[] bytes = address.getAddress();
            if (bytes.length == 16) {
                StringBuilder prefix = new StringBuilder("v6:");
                for (int i = 0; i < 8; i++) {
                    prefix.append(String.format("%02x", bytes[i]));
                }
                return prefix.toString();
            }
            return address.getHostAddress();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    record Rule(String name, HttpMethod method, String pathPrefix, int perMinute) {
    }

    private record Budget(Duration window, int limit) {
    }
}
