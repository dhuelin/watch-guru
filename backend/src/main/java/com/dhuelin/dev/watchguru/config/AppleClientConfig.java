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
 * The {@link RestClient} used for Apple's identity service.
 *
 * <p>The timeouts are short because somebody waits for both calls made with
 * it: one is part of a sign-in, the other of deleting an account, and neither
 * depends on Apple's answer. Redirects are not followed: the body carries the
 * client secret, and Apple documents none.
 */
@Configuration
public class AppleClientConfig {

    @Bean
    RestClient appleRestClient(AppleProperties properties, RestClient.Builder builder) {
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.readTimeout())
                .withRedirects(HttpRedirects.DONT_FOLLOW);

        return builder.clone()
                .baseUrl(properties.baseUrl())
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }
}
