package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * The clients of the two push services.
 *
 * <p>On the JDK's own HTTP client, by name rather than by detection: Apple
 * speaks HTTP/2 only, which it does and keeps one connection for. Redirects
 * are not followed, since every request carries a credential.
 */
@Configuration
public class PushClientConfig {

    @Bean
    RestClient apnsRestClient(NotificationProperties properties, RestClient.Builder builder) {
        return client(properties, builder).baseUrl(properties.apns().baseUrl()).build();
    }

    @Bean
    RestClient fcmRestClient(NotificationProperties properties, RestClient.Builder builder) {
        return client(properties, builder).build();
    }

    private static RestClient.Builder client(NotificationProperties properties, RestClient.Builder builder) {
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.readTimeout())
                .withRedirects(HttpRedirects.DONT_FOLLOW);
        return builder.clone()
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk()
                        .withHttpClientCustomizer(http -> http.version(HttpClient.Version.HTTP_2))
                        .build(settings))
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
    }
}
