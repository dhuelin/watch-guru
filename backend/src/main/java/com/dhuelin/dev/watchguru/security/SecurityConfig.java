package com.dhuelin.dev.watchguru.security;

import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.security.web.SecurityFilterChain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Resource-server security.
 *
 * <p>Replaces the previous arrangement, in which every endpoint took a
 * {@code userId} path variable and believed it. The identity now comes from a
 * signed token and nothing else.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /**
     * One authentication manager per trusted issuer, selected by the token's
     * {@code iss} claim.
     *
     * <p>Built from an explicit issuer-to-manager map rather than
     * {@code JwtIssuerAuthenticationManagerResolver.fromTrustedIssuers(String...)}.
     * That convenience method constructs its own decoders internally, which
     * would quietly discard the audience validators and leave the API accepting
     * tokens minted for other applications.
     *
     * <p>An issuer absent from the map resolves to null, and Spring Security
     * rejects the request. That is what stops a token carrying an attacker's
     * own {@code iss} from pointing this server at a JWK set they control.
     *
     * <p>The providers' issuers are still here alongside this service's own.
     * Apps are expected to exchange a provider token for a session token at
     * {@code POST /api/v1/auth/session} and use that thereafter, but a provider
     * token presented directly is still honoured -- both apps shipped that way,
     * and breaking them from the server side is not an upgrade path.
     */
    @Bean
    JwtIssuerAuthenticationManagerResolver issuerResolver(TrustedIssuers trustedIssuers,
                                                          AccessTokenIssuer accessTokens) {
        Map<String, AuthenticationManager> managers = new LinkedHashMap<>();
        trustedIssuers.decoders().forEach((issuer, decoder) -> managers.put(issuer, managerFor(decoder)));
        managers.put(accessTokens.issuerUri(), managerFor(accessTokens.decoder()));

        AuthenticationManagerResolver<String> byIssuer = managers::get;
        return new JwtIssuerAuthenticationManagerResolver(byIssuer);
    }

    private static AuthenticationManager managerFor(JwtDecoder decoder) {
        return new ProviderManager(new JwtAuthenticationProvider(decoder));
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http,
                                    JwtIssuerAuthenticationManagerResolver issuerResolver) throws Exception {
        return http
                // No browser clients and no cookies: two native apps sending a
                // bearer token. CSRF protects cookie-borne credentials, which
                // this API does not have, and the stateless session policy is
                // what makes that true rather than merely intended.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // The spec describes the API; it is not a way into it.
                        // Served only with WATCH_GURU_API_DOCS_ENABLED=true
                        // (off in production), so these are 404 there.
                        .requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                            .permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // The token endpoints carry their credential in the
                        // body, not the Authorization header, so the filter
                        // chain has nothing to check. They are not unprotected:
                        // each verifies its own credential and returns 401
                        // otherwise. Requiring a bearer token to obtain a
                        // bearer token would be circular.
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/auth/session", "/api/v1/auth/refresh", "/api/v1/auth/logout",
                                "/api/v1/auth/password/**")
                            .permitAll()
                        // A media server holds no account token and cannot be
                        // taught to send one. Its credential is the secret in
                        // the webhook URL, which MediaServerWebhookService
                        // checks in constant time and rejects with 401 -- so
                        // this path is unauthenticated to the filter chain and
                        // guarded inside, exactly as the token endpoints above
                        // are. Two segments and no more: the service and the
                        // token, never a path that walks further.
                        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/*/*").permitAll()
                        // Trakt redirects a browser here, and a browser coming
                        // back from trakt.tv carries no token of ours. The
                        // guard is the single-use state parameter, which names
                        // the user who started the flow; without a valid one
                        // the callback connects nothing.
                        .requestMatchers(HttpMethod.GET, "/api/v1/streaming/trakt/callback").permitAll()
                        // Public web profiles (#258): read-only, for anyone.
                        // Only a profile whose owner turned its page on is
                        // answered; every other handle is a 404, decided in
                        // SocialService.publicProfile. One segment, no more.
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/profiles/*").permitAll()
                        // A shared title's page (#466): what the catalogue
                        // says about it, and nothing about any person.
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/titles/*/*").permitAll()
                        // Which app versions are still served (#327). Read at
                        // launch, before sign-in; the same for everyone.
                        .requestMatchers(HttpMethod.GET, "/api/v1/app-config").permitAll()
                        // Usage totals for the owner (#322). No app account
                        // may read them; AdminStatsController checks its own
                        // key header and answers 404 to everything else.
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/stats").permitAll()
                        // Where plex.tv sends the browser after a sign-in. It
                        // takes no parameters and changes nothing: it only
                        // hands the browser back to the app, which finishes
                        // with its own session.
                        .requestMatchers(HttpMethod.GET, "/api/v1/streaming/plex/callback").permitAll()
                        // Where Apple's web sign-in posts back for the Android
                        // app (#208). It only hands the form on to the app,
                        // whose token is useless without the nonce the app
                        // alone holds; /auth/session is where it is checked.
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/apple/callback").permitAll()
                        // Rewrites the shared streaming-service table and spends
                        // TMDB calls; with no roles, "authenticated" would mean
                        // anybody who has ever signed in. Neither app calls it,
                        // and StreamingServiceReconcileJob does the same work on
                        // a schedule. Closed rather than removed so the
                        // published contract the clients are generated from is
                        // unchanged.
                        .requestMatchers(HttpMethod.POST, "/api/v1/streaming-services/reconcile").denyAll()
                        // Everything else, including every other /api route, needs a token.
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.authenticationManagerResolver(issuerResolver))
                .build();
    }
}
