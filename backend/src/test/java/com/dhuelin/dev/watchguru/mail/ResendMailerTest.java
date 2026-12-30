package com.dhuelin.dev.watchguru.mail;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** When a mail is tried again, and that it is the same mail then (#507). */
class ResendMailerTest {

    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://mail.test");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final List<Duration> waits = new ArrayList<>();
    private final List<String> keys = new ArrayList<>();
    private final ResendMailer mailer = new ResendMailer(
            new MailProperties("key", "Watch Guru <no-reply@example.test>", false, 100, 500), builder.build(), waits::add);

    private RequestMatcher mail() {
        return request -> {
            requestTo("https://mail.test/emails").match(request);
            header("Authorization", "Bearer key").match(request);
            jsonPath("$.to[0]").value("a@example.test").match(request);
            keys.add(request.getHeaders().getFirst("Idempotency-Key"));
        };
    }

    private void send() {
        mailer.send("a@example.test", "Subject", "Text");
    }

    @Test
    @DisplayName("a mail that is taken is sent once")
    void once() {
        server.expect(mail()).andRespond(withSuccess());
        send();
        server.verify();
        assertThat(waits).isEmpty();
        assertThat(keys).doesNotContainNull();
    }

    @Test
    @DisplayName("too many at once and a fault are tried again, as the same mail")
    void triedAgain() {
        server.expect(mail()).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "2"));
        server.expect(mail()).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(mail()).andRespond(withSuccess());
        send();
        server.verify();
        assertThat(waits).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(2));
        assertThat(keys).hasSize(3).containsOnly(keys.getFirst());
    }

    @Test
    @DisplayName("the next mail has a key of its own")
    void nextMail() {
        server.expect(mail()).andRespond(withSuccess());
        server.expect(mail()).andRespond(withSuccess());
        send();
        send();
        assertThat(keys).doesNotHaveDuplicates().hasSize(2);
    }

    @Test
    @DisplayName("a try that timed out and is still being worked on is waited for")
    void stillBeingWorkedOn() {
        server.expect(mail()).andRespond(withException(new SocketTimeoutException("read timed out")));
        server.expect(mail()).andRespond(withStatus(HttpStatus.CONFLICT));
        server.expect(mail()).andRespond(withSuccess());
        send();
        server.verify();
    }

    @Test
    @DisplayName("three tries are all")
    void givesUp() {
        for (int i = 0; i < 3; i++) {
            server.expect(mail()).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        }
        assertThatThrownBy(this::send).isInstanceOf(Mailer.MailException.class);
        server.verify();
        assertThat(waits).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    @Test
    @DisplayName("a refusal stands")
    void refused() {
        server.expect(mail()).andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT));
        server.expect(mail()).andRespond(withStatus(HttpStatus.CONFLICT));
        assertThatThrownBy(this::send).isInstanceOf(Mailer.MailException.class).hasMessageContaining("422");
        assertThatThrownBy(this::send).isInstanceOf(Mailer.MailException.class).hasMessageContaining("409");
        server.verify();
        assertThat(waits).isEmpty();
    }
}
