package com.dhuelin.dev.watchguru.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;

/**
 * Who is asking, for a caller without a token: the client address, read the
 * way {@link RateLimitFilter} reads it, so that both tell callers apart the
 * same way.
 */
@Component
public class ClientAddress {

    private final String clientHeader;

    public ClientAddress(@Value("${watch-guru.rate-limit.client-header:}") String clientHeader) {
        this.clientHeader = clientHeader == null || clientHeader.isBlank() ? null : clientHeader.strip();
    }

    /** The address of the request being answered; empty outside one (a job, a test of a service). */
    public Optional<String> ofCurrentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return Optional.of(of(attributes.getRequest()));
        }
        return Optional.empty();
    }

    public String of(HttpServletRequest request) {
        return RateLimitFilter.clientKey(request, clientHeader);
    }
}
