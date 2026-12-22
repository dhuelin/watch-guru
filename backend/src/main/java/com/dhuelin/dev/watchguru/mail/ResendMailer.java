package com.dhuelin.dev.watchguru.mail;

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
        this.client = builder.baseUrl("https://api.resend.com").build();
    }

    @Override
    public void send(String to, String subject, String text) {
        if (!properties.configured()) {
            if (properties.logCodes()) {
                log.info("Mail not sent (no Resend key) to {}: {}\n{}", to, subject, text);
            } else {
                log.warn("Mail not sent: WATCH_GURU_MAIL_RESEND_API_KEY is not set ({})", subject);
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
