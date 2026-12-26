package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.mail.MailProperties;
import com.dhuelin.dev.watchguru.mail.Mailer;
import com.dhuelin.dev.watchguru.security.DeviceRegion;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Sign up and sign in with an email address and a password (#213).
 *
 * <p>An address is proven before it counts for anything: signing up only
 * mails a six-digit code, and the account (or the password on an existing
 * Apple or Google account with that address) comes into being when the code
 * comes back. So nobody can park a password on somebody else's address and
 * wait for them to arrive with Apple or Google, and every account keeps the
 * one verified address that provider sign-in links on (docs/AUTHENTICATION.md).
 *
 * <p>A code finishes only the sign-up it was mailed for: it comes back
 * together with the password chosen then, so a code somebody else had sent
 * to an address sets nothing.
 *
 * <p>Answers never say whether an address has an account: sign-up and
 * "forgot password" always answer 202 and leave the same trace, a wrong code
 * is answered the same whether or not there was ever a real one, and a wrong
 * password and an unknown address are the same 401, after the same bcrypt
 * work.
 */
@Service
public class PasswordAuthService {

    private static final Logger log = LoggerFactory.getLogger(PasswordAuthService.class);

    static final String SIGN_UP = "SIGN_UP";
    static final String RESET = "RESET";
    static final Duration CODE_TTL = Duration.ofMinutes(15);
    static final int CODE_ATTEMPTS = 5;
    /** Codes one address may be sent per hour, whatever asks. */
    static final int CODES_PER_HOUR = 5;
    /** Wrong codes one address may collect in a day, across every code sent to it. */
    static final int WRONG_CODES_PER_DAY = 10;
    static final Duration WRONG_CODE_WINDOW = Duration.ofHours(24);
    /** Failed password sign-ins per address before a 15-minute pause. */
    static final int FAILURES_BEFORE_PAUSE = 10;
    static final int MIN_LENGTH = 8;
    /** bcrypt reads 72 bytes; more would be cut silently, so it is refused. */
    static final int MAX_BYTES = 72;
    static final String ISSUER = "watch-guru:password";

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]+\\.[^@\\s]{2,}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final AppUserRepository users;
    private final SessionService sessions;
    private final Mailer mailer;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    /** Compared against when the address is unknown, so both cases cost the same. */
    private final String dummyHash = encoder.encode("not a password anyone has");
    private Executor mailExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Cache<String, AtomicInteger> failures = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(15)).maximumSize(100_000).build();

    private final MailBudget mailBudget;

    public PasswordAuthService(JdbcClient jdbc, AppUserRepository users, SessionService sessions, Mailer mailer,
                               MailProperties mail) {
        this.jdbc = jdbc;
        this.users = users;
        this.sessions = sessions;
        this.mailer = mailer;
        this.mailBudget = new MailBudget(mail.codesPerHour(), mail.codesPerDay());
    }

    /** Mails a code that finishes signing up; nothing else happens until it comes back. */
    @Transactional
    public void signUp(String rawEmail, String password, String language) {
        requireMail();
        String email = normalise(rawEmail);
        checkPassword(password);
        Instant now = Instant.now();
        // Hashed on every path, so an address with an account answers no
        // faster than one without.
        String passwordHash = encoder.encode(password);
        Optional<AppUser> existing = users.findByEmail(email);
        if (existing.isPresent() && existing.get().isEmailVerified() && hasPassword(existing.get().getId())) {
            // Says so to the owner of the address only, never to the caller.
            // A stand-in is stored where a code would be, so what the caller
            // sees next is the same as for an address without an account.
            if (canSend(email, now)) {
                record(email, SIGN_UP, standIn(), null, now);
                send(email, CodeMails.alreadyRegistered(language));
            }
            return;
        }
        String code = newCode();
        if (!canSend(email, now)) {
            return;
        }
        record(email, SIGN_UP, code, passwordHash, now);
        send(email, CodeMails.signUp(language, code));
    }

    /**
     * Finishes signing up with the mailed code: makes the account, or adds the password to one.
     *
     * @param password the password the sign-up was started with; the code
     *                 counts only together with it
     */
    @Transactional(noRollbackFor = PasswordAuthException.class)
    public SessionService.Session verify(String rawEmail, String code, String password) {
        requireMail();
        String email = normalise(rawEmail);
        Instant now = Instant.now();
        PendingCode pending = claim(email, SIGN_UP, code, password, now);
        Optional<AppUser> existing = users.findByEmail(email);
        AppUser user;
        boolean created = false;
        if (existing.isPresent()) {
            user = existing.get();
            if (user.getAuthSubject() == null) {
                // A row from before sign-in existed: the proven address claims it.
                user.setAuthSubject(subject(email));
                user.setAuthIssuer(ISSUER);
                user.setEmailVerified(true);
            } else if (!user.isEmailVerified()) {
                // Made by a provider that never checked the address. As with
                // provider sign-in (CurrentUserService), it is not handed over
                // on an address match; the person signs in the way they began.
                throw new PasswordAuthException(HttpStatus.CONFLICT, "account_conflict",
                        "An account already uses this address. Sign in the way you first did.");
            }
        } else {
            user = new AppUser(email, displayName(email));
            user.setAuthSubject(subject(email));
            user.setAuthIssuer(ISSUER);
            user.setEmailVerified(true);
            DeviceRegion.ofCurrentRequest().ifPresent(user::setRegion);
            created = true;
        }
        user.setLastLoginAt(now);
        user = users.saveAndFlush(user);
        boolean replacing = hasPassword(user.getId());
        setPassword(user.getId(), pending.passwordHash(), now);
        if (replacing) {
            // An older sign-up code, used after a password was set: it is a
            // new password all the same, so whoever knew the old one is out.
            sessions.revokeAllFor(user.getId(), "password replaced");
        }
        return created ? sessions.startNew(user, now) : sessions.start(user, now);
    }

    /** Signs in with an address and its password. */
    @Transactional
    public SessionService.Session signIn(String rawEmail, String password) {
        String email = normalise(rawEmail);
        AtomicInteger failed = failures.get(email, key -> new AtomicInteger());
        // Counted before the check, so parallel guesses cannot slip past it.
        if (failed.incrementAndGet() > FAILURES_BEFORE_PAUSE) {
            throw new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                    "Too many tries. Wait 15 minutes, or reset your password.");
        }
        Optional<AppUser> user = users.findByEmail(email).filter(AppUser::isEmailVerified);
        String hash = user.flatMap(u -> passwordHash(u.getId())).orElse(null);
        boolean matches = encoder.matches(password == null ? "" : password, hash != null ? hash : dummyHash);
        if (hash == null || !matches) {
            throw invalidCredentials();
        }
        failures.invalidate(email);
        AppUser account = user.get();
        account.setLastLoginAt(Instant.now());
        return sessions.start(users.save(account), Instant.now());
    }

    /** Mails a code to set a new password, if the address has an account. Always quiet about which. */
    @Transactional
    public void requestReset(String rawEmail, String language) {
        requireMail();
        String email = normalise(rawEmail);
        Instant now = Instant.now();
        Optional<AppUser> user = users.findByEmail(email).filter(AppUser::isEmailVerified);
        if (!canSend(email, now)) {
            return;
        }
        if (user.isEmpty()) {
            // Nothing is mailed, but a stand-in is stored where the code
            // would be: wrong codes are then answered as for an address that
            // has an account.
            record(email, RESET, standIn(), null, now);
            return;
        }
        String code = newCode();
        record(email, RESET, code, null, now);
        send(email, CodeMails.reset(language, code));
    }

    /**
     * Sets a new password with the mailed code and signs in. Every other
     * session of the account ends: whoever knew the old password is out.
     * Also how an Apple or Google account gets a password.
     */
    @Transactional(noRollbackFor = PasswordAuthException.class)
    public SessionService.Session reset(String rawEmail, String code, String password) {
        requireMail();
        String email = normalise(rawEmail);
        checkPassword(password);
        Instant now = Instant.now();
        claim(email, RESET, code, null, now);
        AppUser user = users.findByEmail(email).filter(AppUser::isEmailVerified)
                .orElseThrow(PasswordAuthService::invalidCode);
        setPassword(user.getId(), encoder.encode(password), now);
        sessions.revokeAllFor(user.getId(), "password reset");
        failures.invalidate(email);
        user.setLastLoginAt(now);
        return sessions.start(users.save(user), now);
    }

    /** Clears out codes past their time, nightly with the session cleanup. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${watch-guru.auth.session.cleanup-cron:0 15 4 * * *}")
    @Transactional
    public int purgeExpiredCodes() {
        Instant now = Instant.now();
        jdbc.sql("DELETE FROM email_code_guard WHERE window_start < ?")
                .param(Timestamp.from(now.minus(WRONG_CODE_WINDOW))).update();
        return jdbc.sql("DELETE FROM email_code WHERE expires_at < ?")
                .param(Timestamp.from(now.minus(Duration.ofHours(1)))).update();
    }

    // -- codes --------------------------------------------------------------

    private record PendingCode(long id, String salt, String codeHash, String passwordHash, int attempts) {
    }

    /**
     * The live code for the address and purpose that this is, spent once
     * right, and every other code for the address with it.
     *
     * <p>Any live code counts, not only the newest: somebody else asking for
     * a code for the address must not make the owner's own stop working. A
     * sign-up code counts only with the password it was asked for with, so
     * the code from somebody else's sign-up finishes nothing.
     *
     * <p>A wrong try costs every live code one of its five tries and the
     * address one of its ten a day, whether or not a real code is waiting:
     * the answers to guessing are the same for every address, and a new code
     * is not a fresh start for ever.
     *
     * @param password the sign-up's password; null for a reset, which brings
     *                 its own new one
     */
    private PendingCode claim(String email, String purpose, String code, String password, Instant now) {
        String guard = guardKey(email);
        if (wrongCodesToday(guard, now) >= WRONG_CODES_PER_DAY) {
            throw new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, "too_many_wrong_codes",
                    "Too many wrong codes today. Try again tomorrow.");
        }
        List<PendingCode> live = jdbc.sql("""
                        SELECT id, salt, code_hash, password_hash, attempts FROM email_code
                        WHERE email = ? AND purpose = ? AND expires_at > ?
                        ORDER BY created_at DESC, id DESC FOR UPDATE""")
                .params(email, purpose, Timestamp.from(now))
                .query((rs, i) -> new PendingCode(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getInt(5)))
                .list();
        List<PendingCode> open = live.stream().filter(pending -> pending.attempts() < CODE_ATTEMPTS).toList();
        if (!live.isEmpty() && open.isEmpty()) {
            throw new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                    "Too many wrong codes. Ask for a new one.");
        }
        String presented = code == null ? "" : code.trim();
        for (PendingCode pending : open) {
            boolean right = MessageDigest.isEqual(
                    hash(pending.salt(), presented).getBytes(StandardCharsets.US_ASCII),
                    pending.codeHash().getBytes(StandardCharsets.US_ASCII));
            if (right && SIGN_UP.equals(purpose)) {
                right = pending.passwordHash() != null
                        && encoder.matches(password == null ? "" : password, pending.passwordHash());
            }
            if (right) {
                jdbc.sql("DELETE FROM email_code WHERE email = ? AND purpose = ?").params(email, purpose).update();
                jdbc.sql("DELETE FROM email_code_guard WHERE email_hash = ?").param(guard).update();
                return pending;
            }
        }
        for (PendingCode pending : open) {
            jdbc.sql("UPDATE email_code SET attempts = attempts + 1 WHERE id = ?").param(pending.id()).update();
        }
        int wrong = countWrongCode(guard, now);
        if (wrong >= WRONG_CODES_PER_DAY) {
            log.warn("An address has collected {} wrong codes in a day; codes for it are refused until tomorrow",
                    wrong);
        }
        throw invalidCode();
    }

    /** The address as the wrong-code count keeps it: hashed, since many of them have no account. */
    private static String guardKey(String email) {
        return hash("guard", email);
    }

    private int wrongCodesToday(String guard, Instant now) {
        return jdbc.sql("SELECT failures FROM email_code_guard WHERE email_hash = ? AND window_start > ?")
                .params(guard, Timestamp.from(now.minus(WRONG_CODE_WINDOW)))
                .query(Integer.class).optional().orElse(0);
    }

    /** Counts one wrong code; the day starts with the first. */
    private int countWrongCode(String guard, Instant now) {
        Timestamp dayAgo = Timestamp.from(now.minus(WRONG_CODE_WINDOW));
        return jdbc.sql("""
                        INSERT INTO email_code_guard AS g (email_hash, failures, window_start) VALUES (?, 1, ?)
                        ON CONFLICT (email_hash) DO UPDATE SET
                            failures = CASE WHEN g.window_start > ? THEN g.failures + 1 ELSE 1 END,
                            window_start = CASE WHEN g.window_start > ? THEN g.window_start
                                                ELSE EXCLUDED.window_start END
                        RETURNING failures""")
                .params(guard, Timestamp.from(now), dayAgo, dayAgo)
                .query(Integer.class).single();
    }

    private boolean canSend(String email, Instant now) {
        Integer sent = jdbc.sql("SELECT count(*) FROM email_code WHERE email = ? AND created_at > ?")
                .params(email, Timestamp.from(now.minus(Duration.ofHours(1))))
                .query(Integer.class).single();
        if (sent >= CODES_PER_HOUR) {
            log.info("Not mailing another code to an address that had {} this hour", sent);
            return false;
        }
        return true;
    }

    private void record(String email, String purpose, String code, String passwordHash, Instant now) {
        String salt = HexFormat.of().formatHex(randomBytes(16));
        jdbc.sql("""
                        INSERT INTO email_code (email, purpose, code_hash, salt, password_hash, expires_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(email, purpose, hash(salt, code), salt, passwordHash,
                        Timestamp.from(now.plus(CODE_TTL)), Timestamp.from(now))
                .update();
    }

    /**
     * Sends once the code is stored, off the request: the answer is the same
     * 202 at the same speed whether or not the address has an account, and
     * whether or not the provider is up. A failed send is logged; the person
     * asks for a new code.
     */
    private void send(String email, CodeMails.Mail mail) {
        if (!mailBudget.take(Instant.now())) {
            // Somebody is having mail sent to addresses in bulk, or the app
            // has outgrown the budget: either way the owner needs to look.
            log.error("The budget for sign-in mails is spent; not mailing until it renews"
                    + " (watch-guru.mail.codes-per-hour, codes-per-day)");
            return;
        }
        Runnable delivery = () -> {
            try {
                mailer.send(email, mail.subject(), mail.text());
            } catch (RuntimeException e) {
                log.warn("Could not send a sign-in mail: {}", e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    mailExecutor.execute(delivery);
                }
            });
        } else {
            mailExecutor.execute(delivery);
        }
    }

    /** Tests send in line, to read the mail at once. */
    void useMailExecutor(Executor executor) {
        this.mailExecutor = executor;
    }

    // -- passwords ----------------------------------------------------------

    private boolean hasPassword(long userId) {
        return passwordHash(userId).isPresent();
    }

    private Optional<String> passwordHash(long userId) {
        return jdbc.sql("SELECT password_hash FROM password_credential WHERE user_id = ?")
                .param(userId).query(String.class).optional();
    }

    private void setPassword(long userId, String passwordHash, Instant now) {
        jdbc.sql("""
                        INSERT INTO password_credential (user_id, password_hash, created_at, updated_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (user_id) DO UPDATE SET password_hash = EXCLUDED.password_hash,
                                                            updated_at = EXCLUDED.updated_at""")
                .params(userId, passwordHash, Timestamp.from(now), Timestamp.from(now))
                .update();
    }

    static void checkPassword(String password) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, "weak_password",
                    "Use at least " + MIN_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, "weak_password",
                    "That password is too long. Use up to 64 characters.");
        }
    }

    // -- helpers ------------------------------------------------------------

    static String normalise(String email) {
        String normalised = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (normalised.length() > 320 || !EMAIL.matcher(normalised).matches()) {
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, "invalid_email",
                    "That doesn't look like an email address.");
        }
        return normalised;
    }

    private static String subject(String email) {
        return ISSUER + "|" + email;
    }

    /** The part before the @ until the person picks a name. */
    private static String displayName(String email) {
        String local = email.substring(0, email.indexOf('@'));
        return local.length() > 64 ? local.substring(0, 64) : local;
    }

    private static String newCode() {
        return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    /** Stored where a code would be when none is mailed; nothing a person can type matches it. */
    private static String standIn() {
        return "none:" + HexFormat.of().formatHex(randomBytes(16));
    }

    /** The code routes exist only while a mailed code can arrive. */
    private void requireMail() {
        if (!mailer.available()) {
            throw new PasswordAuthException(HttpStatus.NOT_FOUND, "not_available",
                    "Signing up with email is not available.");
        }
    }

    /**
     * How many sign-in mails may go out in an hour and in a day, to all
     * addresses together. Sign-up mails whatever address it is given, so
     * without a ceiling a stranger could spend the mail quota, and the
     * sending domain's reputation, on addresses of their choice. In memory:
     * a restart renews it, which is fine for a ceiling.
     */
    static final class MailBudget {
        private final int perHour;
        private final int perDay;
        private long hour = -1;
        private long day = -1;
        private int sentThisHour;
        private int sentToday;

        MailBudget(int perHour, int perDay) {
            this.perHour = perHour;
            this.perDay = perDay;
        }

        synchronized boolean take(Instant now) {
            long thisHour = now.getEpochSecond() / 3600;
            long today = now.getEpochSecond() / 86_400;
            if (thisHour != hour) {
                hour = thisHour;
                sentThisHour = 0;
            }
            if (today != day) {
                day = today;
                sentToday = 0;
            }
            if (sentThisHour >= perHour || sentToday >= perDay) {
                return false;
            }
            sentThisHour++;
            sentToday++;
            return true;
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String hash(String salt, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((salt + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PasswordAuthException invalidCredentials() {
        return new PasswordAuthException(HttpStatus.UNAUTHORIZED, "invalid_credentials",
                "That email and password don't match.");
    }

    private static PasswordAuthException invalidCode() {
        return new PasswordAuthException(HttpStatus.BAD_REQUEST, "invalid_code",
                "That code isn't right or has expired.");
    }
}
