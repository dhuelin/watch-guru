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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.ArrayList;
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
        volatile boolean available = true;
        volatile boolean refusing = false;

        @Override
        public void send(String to, String subject, String text) {
            if (refusing) {
                throw new IllegalStateException("the provider answered 503");
            }
            sent.add(new Sent(to, subject, text));
        }

        @Override
        public boolean available() {
            return available;
        }
    }

    private static final Pattern CODE = Pattern.compile("\\b(\\d{6})\\b");
    private static final String PASSWORD = "correct horse battery";

    @Autowired private MockMvc mvc;
    @Autowired private CapturingMailer mailer;
    @Autowired private AppUserRepository users;
    @Autowired private SessionService sessions;
    @Autowired private PasswordAuthService passwordAuth;
    @Autowired private JdbcTemplate jdbc;

    private String email;

    @BeforeEach
    void setUp() {
        mailer.sent.clear();
        mailer.available = true;
        mailer.refusing = false;
        passwordAuth.useMailExecutor(Runnable::run);
        // Its own ceiling for every test, far above what one of them sends.
        passwordAuth.useMailBudget(new PasswordAuthService.MailBudget(1000, 1000));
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
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD)).andExpect(status().isCreated());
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

        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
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
            call("verify", body("email", email, "code", wrong, "password", PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
        }
        call("verify", body("email", email, "code", right, "password", PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        assertThat(users.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("a code works once")
    void codeIsSpent() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        call("verify", body("email", email, "code", code, "password", PASSWORD)).andExpect(status().isCreated());
        call("verify", body("email", email, "code", code, "password", PASSWORD)).andExpect(status().isBadRequest());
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
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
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
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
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

        call("verify", body("email", email, "code", first, "password", PASSWORD)).andExpect(status().isCreated());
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

    // --- hardening (#404) ---------------------------------------------------

    private String wrongCode() {
        return "abcdef";
    }

    private int wrongTriesToday(String address) {
        Integer failures = jdbc.query(
                "SELECT failures FROM email_code_guard WHERE email_hash = ?",
                rs -> rs.next() ? rs.getInt(1) : 0, PasswordAuthService.guardKey(address));
        return failures == null ? 0 : failures;
    }

    /** Sets the day's count for an address, as if that many wrong tries had been made just now. */
    private void givenWrongTriesToday(String address, int failures) {
        jdbc.update("""
                INSERT INTO email_code_guard (email_hash, failures, window_start) VALUES (?, ?, now())
                ON CONFLICT (email_hash) DO UPDATE SET failures = EXCLUDED.failures, window_start = now()""",
                PasswordAuthService.guardKey(address), failures);
    }

    /** As if the address's codes so far had been asked for hours ago: the hour's five are free again. */
    private void anHourLater(String address) {
        jdbc.update("UPDATE email_code SET created_at = created_at - interval '2 hours' WHERE email = ?", address);
    }

    @Test
    @DisplayName("a sign-up code is accepted only with the password of its own sign-up")
    void codeCountsOnlyWithItsOwnPassword() throws Exception {
        // A first sign-up for the address, with one password.
        call("sign-up", body("email", email, "password", "the first sign-up's password"))
                .andExpect(status().isAccepted());
        String first = lastCode();
        // A second sign-up for the same address, with another.
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String second = lastCode();

        if (!first.equals(second)) {
            // The first sign-up's code with the second's password.
            call("verify", body("email", email, "code", first, "password", PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
            // The second sign-up's code with the first's password.
            call("verify", body("email", email, "code", second, "password", "the first sign-up's password"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
            assertThat(users.findByEmail(email)).isEmpty();
            // Each try was compared with both codes, and counted for both.
            assertThat(wrongTriesToday(email)).isEqualTo(4);
        }

        call("verify", body("email", email, "code", second, "password", PASSWORD))
                .andExpect(status().isCreated());

        call("session", body("email", email, "password", "the first sign-up's password"))
                .andExpect(status().isUnauthorized());
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        // The other code went with the one that was used.
        call("verify", body("email", email, "code", first, "password", "the first sign-up's password"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("an older code still works after a newer one was asked for")
    void olderCodeStillWorks() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        String first = lastCode();
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());

        call("verify", body("email", email, "code", first, "password", PASSWORD))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("verifying without the password is refused")
    void verifyNeedsThePassword() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());

        call("verify", body("email", email, "code", lastCode())).andExpect(status().isBadRequest());
        assertThat(users.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("wrong codes are counted across the codes of an address, and the count ends with its day")
    void wrongCodesPerDay() throws Exception {
        int rounds = PasswordAuthService.WRONG_CODES_PER_DAY / PasswordAuthService.CODE_ATTEMPTS;
        for (int round = 0; round < rounds; round++) {
            call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
            for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
                call("verify", body("email", email, "code", wrongCode(), "password", PASSWORD))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("invalid_code"));
            }
        }
        assertThat(wrongTriesToday(email)).isEqualTo(PasswordAuthService.WRONG_CODES_PER_DAY);
        int mailed = mailer.sent.size();

        // Asking again answers as always, but no code is mailed that could not be used.
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(mailed);
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_wrong_codes"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(1L, 86_400L));
        assertThat(users.findByEmail(email)).isEmpty();
        // Being refused does not prolong it.
        assertThat(wrongTriesToday(email)).isEqualTo(PasswordAuthService.WRONG_CODES_PER_DAY);

        // The next day a new code works, and the nightly cleanup drops the old count.
        jdbc.update("UPDATE email_code_guard SET window_start = window_start - interval '25 hours' WHERE email_hash = ?",
                PasswordAuthService.guardKey(email));
        anHourLater(email);
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(mailed + 1);
        passwordAuth.purgeExpiredCodes();
        assertThat(wrongTriesToday(email)).isZero();
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("sign-up and reset codes share the count of an address")
    void wrongCodesAreSharedBetweenSignUpAndReset() throws Exception {
        signUp();
        int perRoute = PasswordAuthService.WRONG_CODES_PER_DAY / 2 / PasswordAuthService.CODE_ATTEMPTS;
        for (int round = 0; round < perRoute; round++) {
            call("reset", body("email", email)).andExpect(status().isAccepted());
            for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
                call("reset/confirm", body("email", email, "code", wrongCode(), "password", PASSWORD))
                        .andExpect(status().isBadRequest());
            }
            call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
            for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
                call("verify", body("email", email, "code", wrongCode(), "password", PASSWORD))
                        .andExpect(status().isBadRequest());
            }
        }
        assertThat(wrongTriesToday(email)).isEqualTo(PasswordAuthService.WRONG_CODES_PER_DAY);

        for (String route : new String[] {"reset/confirm", "verify"}) {
            call(route, body("email", email, "code", wrongCode(), "password", PASSWORD))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("too_many_wrong_codes"));
        }
        // The password still signs in: only codes are refused.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("the right code clears the count of wrong ones")
    void rightCodeClearsTheCount() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        givenWrongTriesToday(email, PasswordAuthService.WRONG_CODES_PER_DAY - 1);
        call("verify", body("email", email, "code", lastCode(), "password", PASSWORD))
                .andExpect(status().isCreated());
        assertThat(wrongTriesToday(email)).isZero();

        // So a reset afterwards has all its tries.
        String newPassword = "a whole new password";
        call("reset", body("email", email)).andExpect(status().isAccepted());
        for (int i = 0; i < 4; i++) {
            call("reset/confirm", body("email", email, "code", wrongCode(), "password", newPassword))
                    .andExpect(status().isBadRequest());
        }
        call("reset/confirm", body("email", email, "code", lastCode(), "password", newPassword))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("wrong codes sent at once are counted one by one")
    void wrongCodesAtOnceAreCountedExactly() throws Exception {
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        givenWrongTriesToday(email, PasswordAuthService.WRONG_CODES_PER_DAY - 1);

        List<String> answers = new CopyOnWriteArrayList<>();
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(5)) {
            for (int i = 0; i < 5; i++) {
                pool.submit(() -> {
                    start.await();
                    var response = call("verify", body("email", email, "code", wrongCode(), "password", PASSWORD))
                            .andReturn().getResponse();
                    answers.add(response.getStatus() + " " + response.getContentAsString()
                            .replaceAll(".*\"code\":\"([a-z_]+)\".*", "$1"));
                    return null;
                });
            }
            start.countDown();
        }

        // One try was left for the day: one is compared, the others are refused.
        assertThat(answers).hasSize(5);
        assertThat(answers).filteredOn(answer -> answer.equals("400 invalid_code")).hasSize(1);
        assertThat(answers).filteredOn(answer -> answer.equals("429 too_many_wrong_codes")).hasSize(4);
        assertThat(wrongTriesToday(email)).isEqualTo(PasswordAuthService.WRONG_CODES_PER_DAY);
    }

    /** The answers (status and code) to six wrong tries on one route, after asking for a code on another. */
    private List<String> wrongTries(String ask, String askBody, String confirm, String address) throws Exception {
        call(ask, askBody).andExpect(status().isAccepted());
        List<String> answers = new ArrayList<>();
        for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS + 1; i++) {
            var response = call(confirm, body("email", address, "code", wrongCode(), "password", PASSWORD))
                    .andReturn().getResponse();
            answers.add(response.getStatus() + " " + response.getContentAsString()
                    .replaceAll(".*\"code\":\"([a-z_]+)\".*", "$1"));
        }
        return answers;
    }

    @Test
    @DisplayName("wrong codes are answered the same for every address")
    void wrongCodesDoNotTellWhoHasAnAccount() throws Exception {
        signUp();
        String known = email;
        String unknown = "nobody-" + UUID.randomUUID() + "@example.test";
        List<String> expected = List.of("400 invalid_code", "400 invalid_code", "400 invalid_code",
                "400 invalid_code", "400 invalid_code", "429 too_many_attempts");

        // Forgot password, for an address with an account and one without.
        assertThat(wrongTries("reset", body("email", known), "reset/confirm", known)).isEqualTo(expected);
        assertThat(wrongTries("reset", body("email", unknown), "reset/confirm", unknown)).isEqualTo(expected);

        // Sign-up, for an address with a password and a new one.
        String fresh = "fresh-" + UUID.randomUUID() + "@example.test";
        assertThat(wrongTries("sign-up", body("email", known, "password", PASSWORD), "verify", known))
                .isEqualTo(expected);
        assertThat(wrongTries("sign-up", body("email", fresh, "password", PASSWORD), "verify", fresh))
                .isEqualTo(expected);
        assertThat(wrongTriesToday(known)).isEqualTo(wrongTriesToday(fresh) * 2);
    }

    @Test
    @DisplayName("where no code is waiting, a try is refused and nothing is counted")
    void triesWithoutACodeAreNotCounted() throws Exception {
        for (int i = 0; i < PasswordAuthService.WRONG_CODES_PER_DAY + 5; i++) {
            call("verify", body("email", email, "code", wrongCode(), "password", PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
            call("reset/confirm", body("email", email, "code", wrongCode(), "password", PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
        }
        assertThat(wrongTriesToday(email)).isZero();

        // The address signs up as if none of that had happened.
        signUp();
    }

    @Test
    @DisplayName("when the ceiling on mails is reached nothing is mailed, and no code exists that could be used")
    void noCodeWithoutAMail() throws Exception {
        signUp();
        // One mail in all, and that one for an address without an account.
        passwordAuth.useMailBudget(new PasswordAuthService.MailBudget(1, 1));
        String other = "other-" + UUID.randomUUID() + "@example.test";
        call("sign-up", body("email", other, "password", PASSWORD)).andExpect(status().isAccepted());
        int mailed = mailer.sent.size();

        // A reset for the account answers as always.
        call("reset", body("email", email)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(mailed);
        // What was stored is not a code: none of the million matches it.
        var stored = jdbc.queryForMap(
                "SELECT salt, code_hash FROM email_code WHERE email = ? AND purpose = 'RESET'", email);
        for (int code = 0; code < 1_000_000; code++) {
            String candidate = String.format(java.util.Locale.ROOT, "%06d", code);
            if (PasswordAuthService.hash((String) stored.get("salt"), candidate).equals(stored.get("code_hash"))) {
                throw new AssertionError("a reset code was stored though nothing was mailed");
            }
        }

        // And a third person's sign-up stores no code and no password either.
        String third = "third-" + UUID.randomUUID() + "@example.test";
        call("sign-up", body("email", third, "password", PASSWORD)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(mailed);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM email_code WHERE email = ? AND password_hash IS NOT NULL", Integer.class, third))
                .isZero();
    }

    @Test
    @DisplayName("a mail the provider refuses leaves no code behind")
    void refusedMailLeavesNoCode() throws Exception {
        mailer.refusing = true;

        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_code WHERE email = ?", Integer.class, email))
                .isZero();

        // Once the provider is back the person just asks again.
        mailer.refusing = false;
        signUp();
        mailer.refusing = true;
        call("reset", body("email", email)).andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_code WHERE email = ?", Integer.class, email))
                .isZero();
    }

    @Test
    @DisplayName("without a way to send mail the code routes are closed; signing in still works")
    void codeRoutesNeedMail() throws Exception {
        signUp();
        mailer.available = false;

        for (String[] route : new String[][] {
                {"sign-up", body("email", email, "password", PASSWORD)},
                {"verify", body("email", email, "code", "123456", "password", PASSWORD)},
                {"reset", body("email", email)},
                {"reset/confirm", body("email", email, "code", "123456", "password", PASSWORD)}}) {
            call(route[0], route[1])
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("not_available"));
        }
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("the ceiling on mails holds for the hour and the day, and renews")
    void mailBudget() {
        PasswordAuthService.MailBudget budget = new PasswordAuthService.MailBudget(2, 3);
        Instant start = Instant.parse("2026-12-26T10:00:00Z");

        assertThat(budget.take(start, true)).isTrue();
        assertThat(budget.take(start.plusSeconds(60), true)).isTrue();
        assertThat(budget.take(start.plusSeconds(120), true)).as("third in the hour").isFalse();
        assertThat(budget.take(start.plusSeconds(3600), true)).as("next hour").isTrue();
        assertThat(budget.take(start.plusSeconds(3700), true)).as("fourth of the day").isFalse();
        assertThat(budget.take(start.plusSeconds(86_400), true)).as("next day").isTrue();
    }

    @Test
    @DisplayName("part of the ceiling is kept for addresses that have an account")
    void mailBudgetKeepsAShareForAccounts() {
        PasswordAuthService.MailBudget budget = new PasswordAuthService.MailBudget(10, 100);
        Instant now = Instant.parse("2026-12-26T10:00:00Z");

        for (int i = 0; i < 8; i++) {
            assertThat(budget.take(now, false)).as("mail %s to an address without an account", i + 1).isTrue();
        }
        assertThat(budget.take(now, false)).as("the ninth of ten").isFalse();
        assertThat(budget.take(now, true)).isTrue();
        assertThat(budget.take(now, true)).isTrue();
        assertThat(budget.take(now, true)).as("the ceiling itself").isFalse();
    }

    @Test
    @DisplayName("a ceiling of nothing is refused at start-up")
    void mailCeilingMustBePositive() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new com.dhuelin.dev.watchguru.mail.MailProperties("", "from@example.test", false, 0, 500))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("codes-per-hour");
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
