package com.dhuelin.dev.watchguru.catalog.translation;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Says that API responses depend on {@code Accept-Language}.
 *
 * <p>They do since the catalogue's text follows it, and a cache that did not
 * know would hand a German title to an English reader. Authenticated
 * responses are already {@code no-store} today; this keeps it right for a
 * future ETag, or a CDN in front of the public routes. Set on every API
 * response rather than only the ones that carry catalogue text, because
 * listing those is a list that would go stale.
 */
@Component
public class VaryByLanguageFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
        chain.doFilter(request, response);
    }
}
