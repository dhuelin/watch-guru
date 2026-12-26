package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The {@link RestClient} used to talk to Trakt.
 *
 * <p>The two Trakt headers are set once here. {@code trakt-api-key} is the
 * client id and identifies the application on every call, authorised or not;
 * {@code trakt-api-version} pins the API this code was written against, so a
 * future version of theirs does not silently change what arrives.
 *
 * <p>Trakt also asks every caller for a {@code User-Agent} that names the
 * application, where the HTTP client's own would only name Java. The number
 * is the generation of this integration, not the app's version: it changes
 * when the way this server talks to Trakt does.
 */
@Configuration
public class TraktClientConfig {

    static final String USER_AGENT = "WatchGuru-Server/2 (+https://watchguru.moonwiselabs.com)";

    @Bean
    RestClient traktRestClient(TraktProperties properties, RestClient.Builder builder) {
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.readTimeout());

        return builder.clone()
                .baseUrl(properties.baseUrl())
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .defaultHeader("trakt-api-version", "2")
                .defaultHeader("trakt-api-key", properties.clientId() == null ? "" : properties.clientId())
                .build();
    }
}
