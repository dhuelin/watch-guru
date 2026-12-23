package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.mail.Mailer;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Email and password sign-in (#213), end to end through the HTTP API. */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.TestPropertySource(properties = "watch-guru.rate-limit.enabled=false")
@Testcontainers
@Import({PostgresTestConfig.class, PasswordAuthOverHttpTest.Config.class})
class PasswordAuthOverHttpTest {

    record Sent(String to, String subject, String text) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean
        @Primary
        CapturingMailer capturingMailer() {
            return new CapturingMailer();
        }
    }

    static class CapturingMailer implements Mailer {
        final List<Sent> sent = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String text) {
            sent.add(new Sent(to, subject, text));
        }
    }

    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");
    private static final String PASSWORD = "correct horse battery";

    @Autowired private MockMvc mvc;
    @Autowired private CapturingMailer mailer;
    @Autowired private AppUserRepository users;
    @Autowired private SessionService sessions;
    @Autowired private PasswordAuthService passwordAuth;

    private String email;

    @BeforeEach
    void setUp() {
        mailer.sent.clear();
        passwordAuth.useMailExecutor(Runnable::run);
        email = "pw-" + UUID.randomUUID() + "@example.test";
    }

    private ResultActions call(String path, String json) throws Exception {
        return call(path, json, "en");
    }

    private ResultActions call(String path, String json, String language) throws Exception {
        return mvc.perform(post("/api/v1/auth/password/" + path)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept-Language", language)
                .content(json));
    }

    private static String body(String... pairs) {
        StringBuilder json = new StringBuilder("{");
        for (int i = 0; i < pairs.length; i += 2) {
            json.append(i == 0 ? "" : ",").append('"').append(pairs[i]).append("\":\"")
                    .append(pairs[i + 1]).append('"');
        }
        return json.append('}').toString();
    }

    private String lastCode() {
        assertThat(mailer.sent).isNotEmpty();
        Sent last = mailer.sent.get(mailer.sent.size() - 1);
        Matcher m = CODE.matcher(last.text());
        assertThat(m.find()).as("a code in: %s", last.text()).isTrue();
        return m.group(1);
    }

    private void signUp() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        call("verify", body("email", email, "code", lastCode())).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("signing up mails a code; the code makes the account and signs in")
    void signUpAndVerify() throws Exception {
        call("sign-up", body("email", email.toUpperCase(), "password", PASSWORD), "de-CH")
                .andExpect(status().isAccepted());
        assertThat(users.findByEmail(email)).as("no account before the code").isEmpty();
        assertThat(mailer.sent).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo(email);
            assertThat(m.text()).contains("Code");
        });

        call("verify", body("email", email, "code", lastCode()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.newAccount").value(true));

        AppUser user = users.findByEmail(email).orElseThrow();
        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getAuthIssuer()).isEqualTo(PasswordAuthService.ISSUER);

        call("session", body("email", email, "password", PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty());
    }

    @Test
    @DisplayName("a wrong password and an unknown address get the same answer")
    void wrongPasswordLooksLikeUnknownAddress() throws Exception {
        signUp();
        call("session", body("email", email, "password", "not the password"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        call("session", body("email", "nobody-" + email, "password", PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
    }

    @Test
    @DisplayName("a wrong code counts; five wrong codes spend it")
    void wrongCodes() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String right = lastCode();
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
            call("verify", body("email", email, "code", wrong))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
        }
        call("verify", body("email", email, "code", right))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        assertThat(users.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("a code works once")
    void codeIsSpent() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        call("verify", body("email", email, "code", code)).andExpect(status().isCreated());
        call("verify", body("email", email, "code", code)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("signing up again with a registered address mails the owner, not a code")
    void alreadyRegistered() throws Exception {
        signUp();
        mailer.sent.clear();
        call("sign-up", body("email", email, "password", "someone else's guess"))
                .andExpect(status().isAccepted());
        assertThat(mailer.sent).singleElement()
                .satisfies(m -> assertThat(CODE.matcher(m.text()).find()).isFalse());
        // The old password still works; the attempt changed nothing.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("an Apple or Google account with the address gets the password, not a second account")
    void addsPasswordToProviderAccount() throws Exception {
        AppUser existing = new AppUser(email, "Provider User");
        existing.setAuthSubject("https://accounts.google.com|" + email);
        existing.setAuthIssuer("https://accounts.google.com");
        existing.setEmailVerified(true);
        existing = users.save(existing);

        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        call("verify", body("email", email, "code", lastCode()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.newAccount").value(false));

        AppUser after = users.findByEmail(email).orElseThrow();
        assertThat(after.getId()).isEqualTo(existing.getId());
        assertThat(after.getAuthIssuer()).isEqualTo("https://accounts.google.com");
    }

    @Test
    @DisplayName("an account whose provider never checked the address is not handed over")
    void unverifiedProviderAccountIsNotAdopted() throws Exception {
        AppUser existing = new AppUser(email, "Unverified");
        existing.setAuthSubject("https://example.test|" + email);
        existing.setAuthIssuer("https://example.test");
        existing.setEmailVerified(false);
        users.save(existing);

        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        call("verify", body("email", email, "code", lastCode()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("account_conflict"));
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("a reset sets a new password and signs out every other session")
    void reset() throws Exception {
        signUp();
        AppUser user = users.findByEmail(email).orElseThrow();
        SessionService.Session other = sessions.start(user, Instant.now());
        mailer.sent.clear();

        call("reset", body("email", email)).andExpect(status().isAccepted());
        String newPassword = "a whole new password";
        call("reset/confirm", body("email", email, "code", lastCode(), "password", newPassword))
                .andExpect(status().isCreated());

        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
        call("session", body("email", email, "password", newPassword)).andExpect(status().isCreated());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.refresh(other.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
    }

    @Test
    @DisplayName("an older sign-up code that replaces a password ends the other sessions")
    void olderCodeReplacingPasswordRevokes() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String first = lastCode();
        AppUser google = new AppUser(email, "Google User");
        google.setAuthSubject("https://accounts.google.com|" + email);
        google.setAuthIssuer("https://accounts.google.com");
        google.setEmailVerified(true);
        google = users.save(google);
        // A reset sets a password while the sign-up code is still live.
        call("reset", body("email", email)).andExpect(status().isAccepted());
        call("reset/confirm", body("email", email, "code", lastCode(), "password", "set by reset"))
                .andExpect(status().isCreated());
        SessionService.Session other = sessions.start(google, Instant.now());

        call("verify", body("email", email, "code", first)).andExpect(status().isCreated());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.refresh(other.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("asking to reset an unknown address answers the same and mails nothing")
    void resetUnknownAddress() throws Exception {
        call("reset", body("email", email)).andExpect(status().isAccepted());
        assertThat(mailer.sent).isEmpty();
    }

    @Test
    @DisplayName("short passwords and odd addresses are refused with a code")
    void validation() throws Exception {
        call("sign-up", body("email", email, "password", "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("weak_password"));
        call("sign-up", body("email", "not-an-address", "password", PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_email"));
        call("sign-up", body("email", email, "password", "ü".repeat(40)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("weak_password"));
        assertThat(mailer.sent).isEmpty();
    }

    @Test
    @DisplayName("an address gets at most five codes an hour")
    void codesPerHour() throws Exception {
        for (int i = 0; i < PasswordAuthService.CODES_PER_HOUR + 2; i++) {
            call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        }
        assertThat(mailer.sent).hasSize(PasswordAuthService.CODES_PER_HOUR);
    }
}
