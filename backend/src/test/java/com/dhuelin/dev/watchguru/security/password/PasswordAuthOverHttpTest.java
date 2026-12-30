package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.config.AuthProperties;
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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

    @Autowired
    private SignInCounters counters;
    @Autowired private MockMvc mvc;
    @Autowired private CapturingMailer mailer;
    @Autowired private AppUserRepository users;
    @Autowired private SessionService sessions;
    @Autowired private PasswordAuthService passwordAuth;
    @Autowired private JdbcTemplate jdbc;

    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired private javax.sql.DataSource dataSource;

    private String email;
    /** The app the person holds: what it asks for, it can redeem. */
    private Device device;

    @BeforeEach
    void setUp() {
        mailer.sent.clear();
        mailer.available = true;
        mailer.refusing = false;
        passwordAuth.useMailExecutor(Runnable::run);
        // Its own ceiling for every test, far above what one of them sends.
        passwordAuth.useMailBudget(new PasswordAuthService.MailBudget(1000, 1000));
        passwordAuth.beforeHashing(() -> { });
        passwordAuth.beforeSettling(() -> { });
        email = "pw-" + UUID.randomUUID() + "@example.test";
        device = new Device();
    }

    /** An app, with the value it made up to tie its codes to itself, and the address it calls from. */
    private static final class Device {
        private static int next = 10;
        final String verifier = (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
        final String challenge = DeviceProof.challengeOf(verifier);
        final String address = "198.51.100." + (next++ % 250 + 1);

        String signUp(String email, String password) {
            return body("email", email, "password", password, "challenge", challenge);
        }

        String verify(String email, String code, String password) {
            return body("email", email, "code", code, "password", password, "verifier", verifier);
        }

        String reset(String email) {
            return body("email", email, "challenge", challenge);
        }

        String confirm(String email, String code, String password) {
            return body("email", email, "code", code, "password", password, "verifier", verifier);
        }
    }


    private ResultActions call(String path, String json) throws Exception {
        return call(path, json, "en");
    }

    private ResultActions call(String path, String json, String language) throws Exception {
        return from(device.address, path, json, language);
    }

    /** A call from somewhere else: another client, as far as the server can tell. */
    private ResultActions from(String address, String path, String json) throws Exception {
        return from(address, path, json, "en");
    }

    private ResultActions from(String address, String path, String json, String language) throws Exception {
        return mvc.perform(post("/api/v1/auth/password/" + path)
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                })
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

    /** Status and code of an answer, as one word pair. */
    private static String answer(ResultActions result) throws Exception {
        var response = result.andReturn().getResponse();
        String code = response.getContentAsString().contains("\"code\"")
                ? " " + response.getContentAsString().replaceAll("(?s).*\"code\":\"([a-z_]+)\".*", "$1")
                : "";
        return response.getStatus() + code;
    }

    private String lastCode() {
        assertThat(mailer.sent).isNotEmpty();
        Sent last = mailer.sent.get(mailer.sent.size() - 1);
        Matcher m = CODE.matcher(last.text());
        assertThat(m.find()).as("a code in: %s", last.text()).isTrue();
        return m.group(1);
    }

    private String wrongCode() {
        return "abcdef";
    }

    private void signUp() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        call("verify", device.verify(email, lastCode(), PASSWORD)).andExpect(status().isCreated());
    }

    private AppUser givenProviderAccount(boolean verified) {
        AppUser account = new AppUser(email, "Provider User");
        account.setAuthSubject("https://accounts.google.com|" + email);
        account.setAuthIssuer("https://accounts.google.com");
        account.setEmailVerified(verified);
        return users.save(account);
    }

    private int tries(String address, String purpose) {
        Integer tries = jdbc.queryForObject(
                "SELECT coalesce(max(attempts), 0) FROM email_code WHERE email = ? AND purpose = ?",
                Integer.class, address, purpose);
        return tries == null ? 0 : tries;
    }

    private int codesWaiting(String address) {
        return jdbc.queryForObject("SELECT count(*) FROM email_code WHERE email = ?", Integer.class, address);
    }

    /** What is counted for an address, and for the address together with a client. */
    private List<String> counterKeys(String address, String client) {
        List<String> keys = new ArrayList<>();
        for (String name : List.of("codes-hour", "codes-day", "password-day")) {
            keys.add(counters.key(name, address));
        }
        for (String name : List.of("codes-hour-client", "codes-day-client", "password-client",
                "password-day-client")) {
            keys.add(counters.key(name, address + "|ip:" + client));
        }
        return keys;
    }

    /** As if everything counted for the address, and for it and these devices, had been counted that much earlier. */
    private void later(String interval, String address, Device... devices) {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        for (Device asking : devices) {
            keys.addAll(counterKeys(address, asking.address));
        }
        for (String key : keys) {
            jdbc.update("UPDATE sign_in_counter SET window_start = window_start - ?::interval,"
                            + " window_end = window_end - ?::interval WHERE counter_key = ?",
                    interval, interval, key);
        }
    }

    // --- signing up and signing in (#213) -----------------------------------

    @Test
    @DisplayName("signing up mails a code; the code makes the account and signs in")
    void signUpAndVerify() throws Exception {
        call("sign-up", device.signUp(email.toUpperCase(), PASSWORD), "de-CH").andExpect(status().isAccepted());
        assertThat(users.findByEmail(email)).as("no account before the code").isEmpty();
        assertThat(mailer.sent).singleElement().satisfies(m -> {
            assertThat(m.to()).isEqualTo(email);
            assertThat(m.text()).contains("Code");
        });

        call("verify", device.verify(email, lastCode(), PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.newAccount").value(true));

        AppUser user = users.findByEmail(email).orElseThrow();
        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getAuthIssuer()).isEqualTo(PasswordAuthService.ISSUER);
        assertThat(mailer.sent).as("nothing but the code is mailed").hasSize(1);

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
    @DisplayName("a wrong code counts; three wrong codes spend it")
    void wrongCodes() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String right = lastCode();
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
            call("verify", device.verify(email, wrong, PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
        }
        assertThat(PasswordAuthService.CODE_ATTEMPTS).isEqualTo(3);
        call("verify", device.verify(email, right, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));
        assertThat(users.findByEmail(email)).isEmpty();

        // A new code has its own tries.
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        call("verify", device.verify(email, lastCode(), PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("a code works once")
    void codeIsSpent() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        call("verify", device.verify(email, code, PASSWORD)).andExpect(status().isCreated());
        call("verify", device.verify(email, code, PASSWORD)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("signing up again with a registered address mails the owner, not a code")
    void alreadyRegistered() throws Exception {
        signUp();
        mailer.sent.clear();
        Device other = new Device();
        from(other.address, "sign-up", other.signUp(email, "someone else's guess")).andExpect(status().isAccepted());
        assertThat(mailer.sent).singleElement()
                .satisfies(m -> assertThat(CODE.matcher(m.text()).find()).isFalse());
        // The old password still works; the attempt changed nothing.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("signing up leaves an Apple or Google account alone; it gets a password through forgot password")
    void providerAccountGetsItsPasswordByReset() throws Exception {
        AppUser existing = givenProviderAccount(true);
        SessionService.Session elsewhere = sessions.start(existing, Instant.now());

        // Signing up with its address mails the owner, and no code.
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        assertThat(mailer.sent).singleElement()
                .satisfies(m -> assertThat(CODE.matcher(m.text()).find()).isFalse());
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM email_code WHERE email = ? AND password_hash IS NOT NULL", Integer.class, email))
                .as("no password waits for the account").isZero();
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
        assertThat(sessions.refresh(elsewhere.refreshToken())).isNotNull();

        // Forgot password sets one, for the same account.
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        call("reset/confirm", device.confirm(email, lastCode(), PASSWORD))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.newAccount").value(false));
        AppUser after = users.findByEmail(email).orElseThrow();
        assertThat(after.getId()).isEqualTo(existing.getId());
        assertThat(after.getAuthIssuer()).isEqualTo("https://accounts.google.com");
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("an account whose provider never checked the address is not handed over")
    void unverifiedProviderAccountIsNotAdopted() throws Exception {
        givenProviderAccount(false);

        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        call("verify", device.verify(email, lastCode(), PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("account_conflict"));
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("an account that came into being after the code was asked for gets no password from it")
    void accountMadeMeanwhile() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        // The person signs in with Google before typing the code.
        AppUser google = givenProviderAccount(true);
        SessionService.Session elsewhere = sessions.start(google, Instant.now());

        call("verify", device.verify(email, code, PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("account_conflict"));
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
        assertThat(sessions.refresh(elsewhere.refreshToken())).as("the Google session goes on").isNotNull();
    }

    @Test
    @DisplayName("a reset sets a new password, signs out every other session and tells the owner by mail")
    void reset() throws Exception {
        signUp();
        AppUser user = users.findByEmail(email).orElseThrow();
        SessionService.Session other = sessions.start(user, Instant.now());
        mailer.sent.clear();

        call("reset", device.reset(email)).andExpect(status().isAccepted());
        String newPassword = "a whole new password";
        call("reset/confirm", device.confirm(email, lastCode(), newPassword), "de").andExpect(status().isCreated());

        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isUnauthorized());
        call("session", body("email", email, "password", newPassword)).andExpect(status().isCreated());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.refresh(other.refreshToken()))
                .isInstanceOf(SessionService.InvalidSessionException.class);
        // The code, and then the notice, in the language of the call that set the password.
        assertThat(mailer.sent).hasSize(2);
        assertThat(mailer.sent.get(1)).satisfies(m -> {
            assertThat(m.to()).isEqualTo(email);
            assertThat(m.subject()).isEqualTo("Für dein Watch-Guru-Konto wurde ein neues Passwort gesetzt");
            assertThat(CODE.matcher(m.text()).find()).isFalse();
        });
    }

    @Test
    @DisplayName("the owner is told of a new password even when the ceiling on mails is reached")
    void ownerIsToldPastTheCeiling() throws Exception {
        signUp();
        mailer.sent.clear();
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        String code = lastCode();
        passwordAuth.useMailBudget(new PasswordAuthService.MailBudget(1, 1));
        // The one mail of the ceiling goes elsewhere.
        Device other = new Device();
        String elsewhere = "other-" + UUID.randomUUID() + "@example.test";
        from(other.address, "sign-up", other.signUp(elsewhere, PASSWORD)).andExpect(status().isAccepted());
        int mailed = mailer.sent.size();

        call("reset/confirm", device.confirm(email, code, "a whole new password")).andExpect(status().isCreated());
        assertThat(mailer.sent).hasSize(mailed + 1);
        assertThat(mailer.sent.get(mailed).subject()).isEqualTo("A new password was set for your Watch Guru account");
    }

    @Test
    @DisplayName("asking to reset an unknown address answers the same and mails nothing")
    void resetUnknownAddress() throws Exception {
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        assertThat(mailer.sent).isEmpty();
    }

    @Test
    @DisplayName("short passwords and odd addresses are refused with a code")
    void validation() throws Exception {
        call("sign-up", device.signUp(email, "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("weak_password"));
        call("sign-up", device.signUp("not-an-address", PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_email"));
        call("sign-up", device.signUp(email, "ü".repeat(40)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("weak_password"));
        assertThat(mailer.sent).isEmpty();
    }

    // --- a code belongs to the app that asked (#404) ------------------------

    @Test
    @DisplayName("a request for a code needs a challenge, and a code its verifier")
    void proofIsRequired() throws Exception {
        // A build from before, or anything that is not a SHA-256 in base64url.
        call("sign-up", body("email", email, "password", PASSWORD)).andExpect(status().isBadRequest());
        call("sign-up", body("email", email, "password", PASSWORD, "challenge", "short")).andExpect(status().isBadRequest());
        call("sign-up", body("email", email, "password", PASSWORD, "challenge", device.challenge + "="))
                .andExpect(status().isBadRequest());
        call("reset", body("email", email)).andExpect(status().isBadRequest());
        assertThat(mailer.sent).isEmpty();
        assertThat(codesWaiting(email)).isZero();

        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        call("verify", body("email", email, "code", code, "password", PASSWORD)).andExpect(status().isBadRequest());
        call("verify", body("email", email, "code", code, "password", PASSWORD, "verifier", "too short"))
                .andExpect(status().isBadRequest());
        call("reset/confirm", body("email", email, "code", code, "password", PASSWORD))
                .andExpect(status().isBadRequest());
        assertThat(users.findByEmail(email)).isEmpty();
        assertThat(tries(email, "SIGN_UP")).as("none of that was a try").isZero();
    }

    @Test
    @DisplayName("the right code, brought by another app than the one that asked, is refused and costs nothing")
    void codeBelongsToTheAppThatAsked() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        Device other = new Device();

        from(other.address, "verify", other.verify(email, code, PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        // Nor with the challenge in place of the verifier: it is what the server keeps.
        from(other.address, "verify", body("email", email, "code", code, "password", PASSWORD,
                "verifier", device.challenge))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        assertThat(users.findByEmail(email)).isEmpty();
        assertThat(tries(email, "SIGN_UP")).isZero();

        call("verify", device.verify(email, code, PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("a reset code is for the app that asked, too")
    void resetCodeBelongsToTheAppThatAsked() throws Exception {
        signUp();
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        String code = lastCode();
        Device other = new Device();

        from(other.address, "reset/confirm", other.confirm(email, code, "somebody else's password"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
        assertThat(tries(email, "RESET")).isZero();
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());

        call("reset/confirm", device.confirm(email, code, "a whole new password")).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("nobody else can use up the tries of a code, with wrong codes or with a code of their own")
    void othersCannotSpendACode() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String code = lastCode();
        Device other = new Device();

        // Wrong codes without a code of one's own: nothing to compare, nothing counted.
        for (int i = 0; i < 25; i++) {
            from(other.address, "verify", other.verify(email, wrongCode(), PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
        }
        // A code of one's own for the address, and its tries used up.
        from(other.address, "sign-up", other.signUp(email, "somebody else's password"))
                .andExpect(status().isAccepted());
        for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS; i++) {
            from(other.address, "verify", other.verify(email, wrongCode(), "somebody else's password"))
                    .andExpect(status().isBadRequest());
        }
        from(other.address, "verify", other.verify(email, wrongCode(), "somebody else's password"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"));

        // The person's own code is as it was.
        call("verify", device.verify(email, code, PASSWORD)).andExpect(status().isCreated());
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        call("session", body("email", email, "password", "somebody else's password"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("a code from before codes had an owner cannot be used")
    void codeWithoutAChallenge() throws Exception {
        String salt = "0123456789abcdef0123456789abcdef";
        jdbc.update("""
                INSERT INTO email_code (email, purpose, code_hash, salt, expires_at, created_at)
                VALUES (?, 'RESET', ?, ?, now() + interval '10 minutes', now())""",
                email, PasswordAuthService.hash(salt, "123456"), salt);
        signUpElsewhere();

        call("reset/confirm", device.confirm(email, "123456", "a whole new password"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_code"));
    }

    /** The account exists, made by other means than this device's codes. */
    private void signUpElsewhere() {
        AppUser account = new AppUser(email, "Somebody");
        account.setAuthSubject(PasswordAuthService.ISSUER + "|" + email);
        account.setAuthIssuer(PasswordAuthService.ISSUER);
        account.setEmailVerified(true);
        users.save(account);
    }

    @Test
    @DisplayName("a sign-up code is accepted only with the password of its own sign-up")
    void codeCountsOnlyWithItsOwnPassword() throws Exception {
        // A first sign-up for the address, with one password.
        call("sign-up", device.signUp(email, "the first sign-up's password")).andExpect(status().isAccepted());
        String first = lastCode();
        // A second sign-up for the same address from the same app, with another.
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String second = lastCode();

        if (!first.equals(second)) {
            // The first sign-up's code with the second's password.
            call("verify", device.verify(email, first, PASSWORD))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
            // The second sign-up's code with the first's password.
            call("verify", device.verify(email, second, "the first sign-up's password"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_code"));
            assertThat(users.findByEmail(email)).isEmpty();
            // Each try was compared with both codes, and counted for both.
            assertThat(jdbc.queryForList("SELECT attempts FROM email_code WHERE email = ?", Integer.class, email))
                    .containsExactly(2, 2);
        }

        call("verify", device.verify(email, second, PASSWORD)).andExpect(status().isCreated());

        call("session", body("email", email, "password", "the first sign-up's password"))
                .andExpect(status().isUnauthorized());
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        // The other code went with the one that was used.
        call("verify", device.verify(email, first, "the first sign-up's password")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("an older code still works after the same app asked for a newer one")
    void olderCodeStillWorks() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        String first = lastCode();
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());

        call("verify", device.verify(email, first, PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("verifying without the password is refused")
    void verifyNeedsThePassword() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());

        call("verify", body("email", email, "code", lastCode(), "verifier", device.verifier))
                .andExpect(status().isBadRequest());
        assertThat(users.findByEmail(email)).isEmpty();
    }

    @Test
    @DisplayName("wrong codes sent at once are counted one by one")
    void wrongCodesAtOnceAreCountedExactly() throws Exception {
        call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());

        List<String> answers = new CopyOnWriteArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 6; i++) {
                pool.submit(() -> {
                    start.await();
                    answers.add(answer(call("verify", device.verify(email, wrongCode(), PASSWORD))));
                    return null;
                });
            }
            start.countDown();
        }

        // Three tries a code: three are compared, the others are refused.
        assertThat(answers).hasSize(6);
        assertThat(answers).filteredOn(answer -> answer.equals("400 invalid_code")).hasSize(3);
        assertThat(answers).filteredOn(answer -> answer.equals("429 too_many_attempts")).hasSize(3);
        assertThat(tries(email, "SIGN_UP")).isEqualTo(3);
    }

    /** The answers to four wrong tries on one route, after asking for a code on another. */
    private List<String> wrongTries(Device asking, String ask, String askBody, String confirm, String address)
            throws Exception {
        from(asking.address, ask, askBody).andExpect(status().isAccepted());
        List<String> answers = new ArrayList<>();
        for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS + 1; i++) {
            answers.add(answer(from(asking.address, confirm, asking.confirm(address, wrongCode(), PASSWORD))));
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
                "429 too_many_attempts");
        Device asking = new Device();

        // Forgot password, for an address with an account and one without.
        assertThat(wrongTries(asking, "reset", asking.reset(known), "reset/confirm", known)).isEqualTo(expected);
        assertThat(wrongTries(asking, "reset", asking.reset(unknown), "reset/confirm", unknown)).isEqualTo(expected);

        // Sign-up, for an address with an account and a new one.
        String fresh = "fresh-" + UUID.randomUUID() + "@example.test";
        assertThat(wrongTries(asking, "sign-up", asking.signUp(known, PASSWORD), "verify", known))
                .isEqualTo(expected);
        assertThat(wrongTries(asking, "sign-up", asking.signUp(fresh, PASSWORD), "verify", fresh))
                .isEqualTo(expected);
    }

    // --- how many codes an address is sent (#404) ---------------------------

    @Test
    @DisplayName("one client gets three codes an hour for an address, the address five, and then the answer says so")
    void codesPerHour() throws Exception {
        Device second = new Device();
        Device third = new Device();
        for (int i = 0; i < PasswordAuthService.CODES_PER_HOUR_AND_CLIENT; i++) {
            call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        }
        call("sign-up", device.signUp(email, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_codes"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(1L, 3600L));
        // A reset counts with the sign-ups.
        call("reset", device.reset(email)).andExpect(status().isTooManyRequests());
        assertThat(mailer.sent).hasSize(3);
        assertThat(codesWaiting(email)).as("a refused request leaves nothing behind").isEqualTo(3);

        // Somebody else still gets theirs: the first client did not use the address's codes up.
        from(second.address, "sign-up", second.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        from(second.address, "reset", second.reset(email)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(PasswordAuthService.CODES_PER_HOUR - 1);

        // Five for the address in all.
        from(third.address, "sign-up", third.signUp(email, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_codes"));

        // An hour later there is room again.
        later("61 minutes", email, device, second, third);
        from(third.address, "sign-up", third.signUp(email, PASSWORD)).andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("one client gets five codes a day for an address, the address ten")
    void codesPerDay() throws Exception {
        Device second = new Device();
        Device third = new Device();
        Device fourth = new Device();
        // The first client: three, and an hour later two more.
        for (int i = 0; i < 3; i++) {
            call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        }
        later("61 minutes", email, device);
        for (int i = 0; i < 2; i++) {
            call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        }
        later("61 minutes", email, device);
        call("sign-up", device.signUp(email, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_codes"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(3600L, 86_400L));

        // Others bring the address to ten: three from one, two from another.
        for (int i = 0; i < 3; i++) {
            from(second.address, "sign-up", second.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        }
        later("61 minutes", email, device, second);
        for (int i = 0; i < 2; i++) {
            from(third.address, "reset", third.reset(email)).andExpect(status().isAccepted());
        }
        later("61 minutes", email, device, second, third);
        assertThat(PasswordAuthService.CODES_PER_DAY).isEqualTo(10);
        assertThat(mailer.sent).as("sign-up codes; the address has no account to reset").hasSize(8);
        from(fourth.address, "sign-up", fourth.signUp(email, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_codes"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(3600L, 86_400L));

        // The next day the address has its codes again, and the hourly cleanup drops the old counts.
        later("25 hours", email, device, second, third, fourth);
        passwordAuth.purgeCounters();
        for (Device asked : List.of(device, second, third, fourth)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM sign_in_counter WHERE counter_key = ANY (?)",
                    Integer.class, (Object) counterKeys(email, asked.address).toArray(String[]::new))).isZero();
        }
        from(fourth.address, "sign-up", fourth.signUp(email, PASSWORD)).andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("the cleanup drops a short window soon after its end, and leaves the longer ones")
    void countersGoWhenTheirWindowEnds() throws Exception {
        signUp();
        call("session", body("email", email, "password", "a typo")).andExpect(status().isUnauthorized());
        String who = email + "|ip:" + device.address;
        later("16 minutes", email, device);
        // One from before the window had an end in the table.
        String old = counters.key("password-day", "old-" + email);
        jdbc.update("INSERT INTO sign_in_counter (counter_key, hits, window_start) VALUES (?, 1, now())", old);

        passwordAuth.purgeCounters();

        assertThat(counted(counters.key("password-client", who))).as("fifteen minutes").isZero();
        assertThat(counted(counters.key("password-day-client", who))).as("a day").isOne();
        assertThat(counted(old)).isOne();
        jdbc.update("UPDATE sign_in_counter SET window_start = now() - interval '25 hours' WHERE counter_key = ?", old);
        passwordAuth.purgeCounters();
        assertThat(counted(old)).isZero();
    }

    private int counted(String key) {
        return jdbc.queryForObject("SELECT count(*) FROM sign_in_counter WHERE counter_key = ?", Integer.class, key);
    }

    @Test
    @DisplayName("a counter that starts again gets a new end, so the cleanup leaves it")
    void restartedCounterIsKept() {
        String key = counters.key("password-client", "restart-" + email);
        Instant first = Instant.now().minus(Duration.ofMinutes(20));
        counters.hit(key, PasswordAuthService.PAUSE, first);
        counters.hit(key, PasswordAuthService.PAUSE, first.plus(Duration.ofMinutes(18)));

        counters.purge(Instant.now());

        assertThat(counted(key)).isOne();
        // And goes when that window is over.
        counters.purge(first.plus(Duration.ofMinutes(34)));
        assertThat(counted(key)).isZero();
    }

    @Test
    @DisplayName("a counter's key depends on the server's secret")
    void keysNeedTheServersSecret() {
        String one = withSecret("one-secret-of-more-than-32-bytes-for-a-test").key("password-day", email);

        assertThat(one).hasSize(64)
                .isEqualTo(withSecret("one-secret-of-more-than-32-bytes-for-a-test").key("password-day", email))
                .isNotEqualTo(withSecret("two-secret-of-more-than-32-bytes-for-a-test").key("password-day", email))
                .isNotEqualTo(counters.key("password-day", email));
        assertThat(counters.key("password-day", email)).isNotEqualTo(counters.key("codes-day", email));
    }

    private static SignInCounters withSecret(String secret) {
        return new SignInCounters(null, new AuthProperties(null, null, true, new AuthProperties.Session(
                secret, "issuer", "audience", Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofSeconds(60))));
    }

    @Test
    @DisplayName("the limit on codes is the same for every address")
    void codeLimitDoesNotTellWhoHasAnAccount() throws Exception {
        signUp();
        String known = email;
        String unknown = "nobody-" + UUID.randomUUID() + "@example.test";
        Device asking = new Device();
        List<String> expected = List.of("202", "202", "202", "429 too_many_codes");

        for (String address : List.of(known, unknown)) {
            List<String> answers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                answers.add(answer(from(asking.address, "reset", asking.reset(address))));
            }
            assertThat(answers).as("forgot password for %s", address).isEqualTo(expected);
        }
        later("25 hours", known, asking);
        String fresh = "fresh-" + UUID.randomUUID() + "@example.test";
        for (String address : List.of(known, fresh)) {
            List<String> answers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                answers.add(answer(from(asking.address, "sign-up", asking.signUp(address, PASSWORD))));
            }
            assertThat(answers).as("sign-up for %s", address).isEqualTo(expected);
        }
    }

    @Test
    @DisplayName("requests for a code sent at once are counted one by one")
    void codesAskedForAtOnceAreCountedExactly() throws Exception {
        Device asking = new Device();
        List<String> answers = new CopyOnWriteArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                pool.submit(() -> {
                    start.await();
                    answers.add(answer(from(asking.address, "sign-up", asking.signUp(email, PASSWORD))));
                    return null;
                });
            }
            start.countDown();
        }
        assertThat(answers).hasSize(8);
        assertThat(answers.stream().filter("202"::equals)).hasSize(PasswordAuthService.CODES_PER_HOUR_AND_CLIENT);
        assertThat(answers.stream().filter("429 too_many_codes"::equals))
                .hasSize(8 - PasswordAuthService.CODES_PER_HOUR_AND_CLIENT);
        assertThat(mailer.sent).hasSize(PasswordAuthService.CODES_PER_HOUR_AND_CLIENT);
    }

    @Test
    @DisplayName("a sign-up the limits refuse is refused before the password is hashed")
    void refusedSignUpCostsNoHash() throws Exception {
        for (int i = 0; i < PasswordAuthService.CODES_PER_HOUR_AND_CLIENT; i++) {
            call("sign-up", device.signUp(email, PASSWORD)).andExpect(status().isAccepted());
        }
        var hashed = new java.util.concurrent.atomic.AtomicInteger();
        passwordAuth.beforeHashing(hashed::incrementAndGet);

        call("sign-up", device.signUp(email, PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_codes"));
        assertThat(hashed).hasValue(0);
    }

    @Test
    @DisplayName("neither signing in nor signing up holds a database connection while the password is hashed")
    void hashingHoldsNoConnection() throws Exception {
        signUp();
        var pool = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
        List<Integer> held = new ArrayList<>();
        // Runs on the request's thread, right before the hash: a connection the request held would never show as free.
        passwordAuth.beforeHashing(() -> {
            int least = Integer.MAX_VALUE;
            for (int looks = 0; looks < 20 && least > 0; looks++) {
                least = Math.min(least, pool.getActiveConnections());
                if (least > 0) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            held.add(least);
        });

        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        String other = "other-" + UUID.randomUUID() + "@example.test";
        call("sign-up", device.signUp(other, PASSWORD)).andExpect(status().isAccepted());

        assertThat(held).as("connections out while hashing, for sign-in and sign-up").containsExactly(0, 0);
    }

    // --- password tries (#404) ----------------------------------------------

    @Test
    @DisplayName("ten wrong passwords pause that client for the address, and nobody else")
    void passwordPauseIsPerClient() throws Exception {
        signUp();
        Device stranger = new Device();
        for (int i = 0; i < PasswordAuthService.FAILURES_BEFORE_PAUSE; i++) {
            from(stranger.address, "session", body("email", email, "password", "guess " + i))
                    .andExpect(status().isUnauthorized());
        }
        // Paused, whatever it brings now.
        from(stranger.address, "session", body("email", email, "password", PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(1L, 900L));

        // The owner, from their own device, signs in as ever.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());

        // And the pause ends by itself.
        later("16 minutes", email, stranger);
        from(stranger.address, "session", body("email", email, "password", "one more guess"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the pause is the same for an address without an account")
    void passwordPauseDoesNotTellWhoHasAnAccount() throws Exception {
        signUp();
        String unknown = "nobody-" + UUID.randomUUID() + "@example.test";
        Device asking = new Device();
        for (String address : List.of(email, unknown)) {
            List<String> answers = new ArrayList<>();
            for (int i = 0; i < PasswordAuthService.FAILURES_BEFORE_PAUSE + 1; i++) {
                answers.add(answer(from(asking.address, "session", body("email", address, "password", "guess " + i))));
            }
            assertThat(answers.subList(0, 10)).as("tries for %s", address).containsOnly("401 invalid_credentials");
            assertThat(answers.get(10)).isEqualTo("429 too_many_attempts");
        }
    }

    @Test
    @DisplayName("a sign-in that works starts the count again")
    void rightPasswordClearsTheCount() throws Exception {
        signUp();
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < PasswordAuthService.FAILURES_BEFORE_PAUSE - 1; i++) {
                call("session", body("email", email, "password", "typo " + i)).andExpect(status().isUnauthorized());
            }
            call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        }
    }

    @Test
    @DisplayName("one client has a share of an address's failed sign-ins per day, and using it up pauses that client only")
    void passwordFailuresPerDayAndClient() throws Exception {
        signUp();
        Device stranger = new Device();
        // All but one of its share, as if made today in rounds with pauses in between.
        jdbc.update("INSERT INTO sign_in_counter (counter_key, hits, window_start) VALUES (?, ?, now())",
                counters.key("password-day-client", email + "|ip:" + stranger.address),
                PasswordAuthService.FAILURES_PER_DAY_AND_CLIENT - 1);
        from(stranger.address, "session", body("email", email, "password", "the last of its share"))
                .andExpect(status().isUnauthorized());

        // Paused for the rest of the day, whatever it brings now.
        from(stranger.address, "session", body("email", email, "password", PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(3600L, 86_400L));

        // The owner, from their own device, signs in as ever.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());

        // And the day ends by itself.
        later("25 hours", email, stranger);
        from(stranger.address, "session", body("email", email, "password", "one more guess"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("one client's failed sign-ins are also counted over all addresses, and signing in to its own does not reset that")
    void passwordFailuresOfOneClientOverAllAddresses() throws Exception {
        signUp();
        Device stranger = new Device();
        // All but two, over many addresses.
        jdbc.update("INSERT INTO sign_in_counter (counter_key, hits, window_start) VALUES (?, ?, now())"
                        + " ON CONFLICT (counter_key) DO UPDATE SET hits = EXCLUDED.hits, window_start = now()",
                counters.key("password-hour-of-client", "ip:" + stranger.address),
                PasswordAuthService.FAILURES_PER_HOUR_OF_CLIENT - 2);
        String next = "next-" + UUID.randomUUID() + "@example.test";
        from(stranger.address, "session", body("email", next, "password", "a leaked one"))
                .andExpect(status().isUnauthorized());
        from(stranger.address, "session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
        from(stranger.address, "session", body("email", "x" + next, "password", "a leaked one"))
                .andExpect(status().isUnauthorized());

        // Paused for every address, also one it has not tried yet.
        from(stranger.address, "session", body("email", "y" + next, "password", "a leaked one"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(3000L, 3600L));
        // Nobody else is.
        call("session", body("email", email, "password", PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("failed sign-ins for an address are also limited per day, until the day is over or a reset")
    void passwordFailuresPerDay() throws Exception {
        signUp();
        // Ninety-nine from all over, as if made today.
        jdbc.update("INSERT INTO sign_in_counter (counter_key, hits, window_start) VALUES (?, ?, now())",
                counters.key("password-day", email), PasswordAuthService.FAILURES_PER_DAY - 1);
        Device stranger = new Device();
        from(stranger.address, "session", body("email", email, "password", "the hundredth"))
                .andExpect(status().isUnauthorized());

        call("session", body("email", email, "password", PASSWORD))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_attempts"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After")))
                        .isBetween(3600L, 86_400L));

        // A reset opens it again.
        mailer.sent.clear();
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        call("reset/confirm", device.confirm(email, lastCode(), "a whole new password"))
                .andExpect(status().isCreated());
        Device another = new Device();
        from(another.address, "session", body("email", email, "password", "a whole new password"))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("wrong passwords sent at once are counted one by one")
    void wrongPasswordsAtOnceAreCountedExactly() throws Exception {
        signUp();
        Device stranger = new Device();
        List<String> answers = new CopyOnWriteArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(14)) {
            for (int i = 0; i < 14; i++) {
                String guess = "guess " + i;
                pool.submit(() -> {
                    start.await();
                    answers.add(answer(from(stranger.address, "session", body("email", email, "password", guess))));
                    return null;
                });
            }
            start.countDown();
        }

        assertThat(answers).hasSize(14);
        assertThat(answers).filteredOn(answer -> answer.equals("401 invalid_credentials")).hasSize(10);
        assertThat(answers).filteredOn(answer -> answer.equals("429 too_many_attempts")).hasSize(4);
    }

    // --- one address, one thing at a time (#504) ----------------------------

    @Test
    @DisplayName("a password that is replaced while a sign-in with it is on its way does not sign in")
    void signInWhileThePasswordIsReset() throws Exception {
        signUp();
        mailer.sent.clear();
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        String code = lastCode();
        // Between the moment the password was found right and the moment the session would be made.
        passwordAuth.beforeSettling(() -> {
            try {
                call("reset/confirm", device.confirm(email, code, "a whole new password"))
                        .andExpect(status().isCreated());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        Device elsewhere = new Device();
        from(elsewhere.address, "session", body("email", email, "password", PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));

        passwordAuth.beforeSettling(() -> { });
        Long user = users.findByEmail(email).orElseThrow().getId();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM refresh_token WHERE user_id = ? AND revoked_at IS NULL", Integer.class, user))
                .as("the one session left is the reset's own").isEqualTo(1);
    }

    @Test
    @DisplayName("whatever reads or changes what an address has waits for the address's turn")
    void everythingTakesTheAddressesTurn() throws Exception {
        signUp();
        mailer.sent.clear();
        call("reset", device.reset(email)).andExpect(status().isAccepted());
        String code = lastCode();
        Device asking = new Device();
        List<String> names = List.of("sign-in", "sign-up", "verify", "reset", "reset/confirm");
        List<java.util.concurrent.Callable<String>> calls = List.of(
                () -> answer(from(asking.address, "session", body("email", email, "password", PASSWORD))),
                () -> answer(from(asking.address, "sign-up", asking.signUp(email, PASSWORD))),
                () -> answer(from(asking.address, "verify", asking.verify(email, wrongCode(), PASSWORD))),
                () -> answer(from(asking.address, "reset", asking.reset(email))),
                () -> answer(call("reset/confirm", device.confirm(email, code, "a whole new password"))));
        List<String> expected = List.of("201", "202", "400 invalid_code", "202", "201");

        var transactions = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        List<String> didNotWait = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(1)) {
            for (int i = 0; i < calls.size(); i++) {
                var call = calls.get(i);
                String name = names.get(i);
                Future<String> answer = transactions.execute(status -> {
                    // Somebody else's turn for this address.
                    jdbc.queryForList("SELECT pg_advisory_xact_lock(9603, hashtext(?))", email);
                    Future<String> pending = pool.submit(call);
                    // Postgres says whether the call waits for an address's turn; the clock could only guess.
                    boolean waits = false;
                    for (int looks = 0; looks < 200 && !waits && !pending.isDone(); looks++) {
                        waits = jdbc.queryForObject("""
                                SELECT count(*) FROM pg_locks
                                WHERE locktype = 'advisory' AND classid = 9603 AND NOT granted
                                  AND database = (SELECT oid FROM pg_database WHERE datname = current_database())""",
                                Integer.class) > 0;
                        if (!waits) {
                            try {
                                Thread.sleep(50);
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        }
                    }
                    if (!waits) {
                        didNotWait.add(name);
                    }
                    return pending;
                });
                // The turn is free again: the call goes through.
                answers.add(answer.get(20, TimeUnit.SECONDS));
            }
        }
        assertThat(didNotWait).as("calls that did not wait for the address's turn").isEmpty();
        assertThat(answers).isEqualTo(expected);
    }

    // --- mail (#404) --------------------------------------------------------

    @Test
    @DisplayName("when the ceiling on mails is reached nothing is mailed, and no code exists that could be used")
    void noCodeWithoutAMail() throws Exception {
        signUp();
        // One mail in all, and that one for an address without an account.
        passwordAuth.useMailBudget(new PasswordAuthService.MailBudget(1, 1));
        String other = "other-" + UUID.randomUUID() + "@example.test";
        call("sign-up", device.signUp(other, PASSWORD)).andExpect(status().isAccepted());
        int mailed = mailer.sent.size();

        // A reset for the account answers as always.
        call("reset", device.reset(email)).andExpect(status().isAccepted());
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
        call("sign-up", device.signUp(third, PASSWORD)).andExpect(status().isAccepted());
        assertThat(mailer.sent).hasSize(mailed);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM email_code WHERE email = ? AND password_hash IS NOT NULL", Integer.class, third))
                .isZero();
    }

    @Test
    @DisplayName("a mail the provider refuses leaves a stand-in: nothing can be redeemed, and tries are answered as always")
    void refusedMailLeavesAStandIn() throws Exception {
        signUp();
        String unknown = "nobody-" + UUID.randomUUID() + "@example.test";
        mailer.sent.clear();
        mailer.refusing = true;

        java.util.Map<String, List<String>> answers = new java.util.LinkedHashMap<>();
        for (boolean signingUp : List.of(true, false)) {
            for (String address : List.of(email, unknown)) {
                Device asking = new Device();
                from(asking.address, signingUp ? "sign-up" : "reset",
                        signingUp ? asking.signUp(address, PASSWORD) : asking.reset(address))
                        .andExpect(status().isAccepted());
                List<String> tries = new ArrayList<>();
                for (int i = 0; i < PasswordAuthService.CODE_ATTEMPTS + 1; i++) {
                    tries.add(answer(from(asking.address, signingUp ? "verify" : "reset/confirm", signingUp
                            ? asking.verify(address, wrongCode(), PASSWORD)
                            : asking.confirm(address, wrongCode(), "a whole new password"))));
                }
                answers.put((signingUp ? "sign-up" : "reset") + (address.equals(email) ? ", account" : ", no account"),
                        tries);
            }
        }
        assertThat(mailer.sent).isEmpty();
        // With or without an account, with or without a mail: the same four answers.
        assertThat(answers).hasSize(4).allSatisfy((flow, tries) -> assertThat(tries).as(flow).containsExactly(
                "400 invalid_code", "400 invalid_code", "400 invalid_code", "429 too_many_attempts"));

        // What the refused mails left behind are not codes: none of the million matches, and no password waits.
        var stored = jdbc.queryForList(
                "SELECT salt, code_hash, password_hash FROM email_code WHERE email IN (?, ?)", email, unknown);
        assertThat(stored).hasSize(4).allSatisfy(row -> assertThat(row.get("password_hash")).isNull());
        for (int code = 0; code < 1_000_000; code++) {
            String candidate = String.format(java.util.Locale.ROOT, "%06d", code);
            for (var row : stored) {
                if (PasswordAuthService.hash((String) row.get("salt"), candidate).equals(row.get("code_hash"))) {
                    throw new AssertionError("a code was left though its mail was refused");
                }
            }
        }

        // Once the provider is back the person just asks again.
        mailer.refusing = false;
        Device again = new Device();
        from(again.address, "sign-up", again.signUp(unknown, PASSWORD)).andExpect(status().isAccepted());
        from(again.address, "verify", again.verify(unknown, lastCode(), PASSWORD)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("without a way to send mail the code routes are closed; signing in still works")
    void codeRoutesNeedMail() throws Exception {
        signUp();
        mailer.available = false;

        for (String[] route : new String[][] {
                {"sign-up", device.signUp(email, PASSWORD)},
                {"verify", device.verify(email, "123456", PASSWORD)},
                {"reset", device.reset(email)},
                {"reset/confirm", device.confirm(email, "123456", PASSWORD)}}) {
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
}
