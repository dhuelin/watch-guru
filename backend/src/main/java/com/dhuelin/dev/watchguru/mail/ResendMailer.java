package com.dhuelin.dev.watchguru.mail;

import com.dhuelin.dev.watchguru.provider.resilience.RetryPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Mail through Resend's HTTP API (https://resend.com/docs/api-reference/emails/send-email).
 * Without an API key nothing is sent: the mail is logged instead, and its text
 * only when {@code watch-guru.mail.log-codes} is on for local development.
 */
@Component
public class ResendMailer implements Mailer {

    private static final Logger log = LoggerFactory.getLogger(ResendMailer.class);

    /**
     * Twice more, soon: somebody is waiting for the code, and a mail that is
     * given up on takes its code with it. Sent off the request, so nobody's
     * request waits for this.
     */
    private static final RetryPolicy RETRIES =
            new RetryPolicy(3, Duration.ofSeconds(1), Duration.ofSeconds(4), Duration.ofSeconds(10));

    private final MailProperties properties;
    private final RestClient client;
    private final Consumer<Duration> pause;

    @Autowired
    public ResendMailer(MailProperties properties, RestClient.Builder builder) {
        this(properties, bounded(builder), ResendMailer::sleep);
    }

    /** Tests bring a client of their own and do not wait. */
    ResendMailer(MailProperties properties, RestClient client, Consumer<Duration> pause) {
        this.properties = properties;
        this.client = client;
        this.pause = pause;
    }

    private static RestClient bounded(RestClient.Builder builder) {
        // Bounded, like every outside call: a hung provider must not hold a
        // thread for ever.
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(15));
        return builder.clone()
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
                // A fixed text.
                log.warn("Mail not sent: WATCH_GURU_MAIL_RESEND_API_KEY is not set");
            }
            return;
        }
        // One key for all tries of this mail: a try that timed out may have
        // been taken all the same, and must not send it twice.
        String key = UUID.randomUUID().toString();
        for (int attempt = 1; ; attempt++) {
            try {
                post(to, subject, text, key);
                return;
            } catch (RestClientException e) {
                if (attempt >= RETRIES.maxAttempts() || !worthAnotherTry(e, attempt)) {
                    throw new MailException("Resend did not accept the mail" + status(e), e);
                }
                pause.accept(RETRIES.backoffFor(attempt, e));
            }
        }
    }

    /**
     * A 409 after the first try says that the try before it is still being
     * worked on; the next one is answered with what became of it.
     */
    private static boolean worthAnotherTry(RestClientException e, int attempt) {
        return RETRIES.isRetryable(e) || (attempt > 1 && e instanceof HttpClientErrorException.Conflict);
    }

    /** The status alone: an answer's text can name the address. */
    private static String status(RestClientException e) {
        return e instanceof RestClientResponseException answered ? " (" + answered.getStatusCode().value() + ")" : "";
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MailException("Interrupted while waiting to try a mail again", e);
        }
    }

    private void post(String to, String subject, String text, String key) {
        client.post()
                .uri("/emails")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.resendApiKey())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("from", properties.from(), "to", List.of(to), "subject", subject, "text", text))
                .retrieve()
                .toBodilessEntity();
    }
}
