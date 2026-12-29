package com.dhuelin.dev.watchguru.config;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** What every call to Trakt carries, as the real client sends it. */
class TraktClientConfigTest {

    @Test
    @DisplayName("every call names the application: key, API version and a User-Agent of its own")
    void namesTheApplication() throws Exception {
        AtomicReference<Headers> seen = new AtomicReference<>();
        HttpServer trakt = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        trakt.createContext("/", exchange -> {
            seen.set(exchange.getRequestHeaders());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        trakt.start();
        try {
            String address = "http://127.0.0.1:" + trakt.getAddress().getPort();
            TraktProperties properties = new TraktProperties("the-client-id", "secret", address, address,
                    address + "/oauth/authorize", "", 100, 20, Duration.ofMinutes(10),
                    Duration.ofSeconds(5), Duration.ofSeconds(15), "watchguru://trakt/callback",
                    200, Duration.ofSeconds(1), Duration.ofHours(24));
            RestClient client = new TraktClientConfig().traktRestClient(properties, RestClient.builder());

            client.get().uri("/sync/history").retrieve().toBodilessEntity();

            assertThat(seen.get().getFirst("trakt-api-key")).isEqualTo("the-client-id");
            assertThat(seen.get().getFirst("trakt-api-version")).isEqualTo("2");
            assertThat(seen.get().getFirst("User-Agent")).startsWith("WatchGuru-Server/").doesNotContain("Java");
        } finally {
            trakt.stop(0);
        }
    }
}
