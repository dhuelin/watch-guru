package com.dhuelin.dev.watchguru.mail;

import java.time.Duration;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Map;

/**
 * Mail through Resend's HTTP API (https://resend.com/docs/api-reference/emails/send-email).
 * Without an API key nothing is sent: the mail is logged instead, and its text
 * only when {@code watch-guru.mail.log-codes} is on for local development.
 */
@Component
public class ResendMailer implements Mailer {

    private static final Logger log = LoggerFactory.getLogger(ResendMailer.class);

    private final MailProperties properties;
    private final RestClient client;

    public ResendMailer(MailProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        // Bounded, like every outside call: a hung provider must not hold a
        // thread for ever.
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(15));
        this.client = builder.clone()
                .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(settings))
                .baseUrl("https://api.resend.com")
                .build();
    }

    /** With a key, or in local development where the mail is logged instead. */
    @Override
    public boolean available() {
        return properties.configured() || properties.logCodes();
    }

    @Override
    public void send(String to, String subject, String text) {
        if (!properties.configured()) {
            if (properties.logCodes()) {
                log.info("Mail not sent (no Resend key) to {}: {}\n{}", to, subject, text);
            } else {
                // Not the subject: a code mail carries its code there.
                log.warn("Mail not sent: WATCH_GURU_MAIL_RESEND_API_KEY is not set");
            }
            return;
        }
        try {
            client.post()
                    .uri("/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.resendApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("from", properties.from(), "to", List.of(to), "subject", subject, "text", text))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw new MailException("Resend did not accept the mail", e);
        }
    }
}
