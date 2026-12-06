package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The {@link RestClient} used for plex.tv and for users' own Plex servers.
 *
 * <p>Plex wants to know which application is asking on every call, authorised
 * or not, so the product and client identifier are set once here. JSON is
 * asked for explicitly because a Plex server answers in XML otherwise.
 *
 * <p>Redirects are never followed. A user's server is the one address this
 * service calls that somebody else chose, and following a redirect from it
 * would undo the address checks made before the call.
 */
@Configuration
public class PlexClientConfig {

    @Bean
    RestClient plexRestClient(PlexProperties properties, RestClient.Builder builder) {
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.readTimeout())
                .withRedirects(HttpRedirects.DONT_FOLLOW);

        return builder.clone()
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader("X-Plex-Product", properties.product())
                .defaultHeader("X-Plex-Client-Identifier", properties.clientIdentifier())
                .build();
    }
}
