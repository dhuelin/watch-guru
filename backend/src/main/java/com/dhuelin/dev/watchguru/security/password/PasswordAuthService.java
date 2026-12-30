package com.dhuelin.dev.watchguru.security.password;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import com.dhuelin.dev.watchguru.mail.MailProperties;
import com.dhuelin.dev.watchguru.mail.Mailer;
import com.dhuelin.dev.watchguru.security.ClientAddress;
import com.dhuelin.dev.watchguru.security.DeviceRegion;
import com.dhuelin.dev.watchguru.security.session.SessionService;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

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
import java.util.regex.Pattern;

/**
 * Sign up and sign in with an email address and a password (#213).
 *
 * <p>An address is proven before it counts for anything: signing up only
 * mails a six-digit code, and the account comes into being when the code
 * comes back. So nobody can park a password on somebody else's address and
 * wait for them to arrive with Apple or Google, and every account keeps the
 * one verified address that provider sign-in links on (docs/AUTHENTICATION.md).
 * Signing up never touches an account that exists: an Apple or Google
 * account gets a password through "forgot password", which ends its other
 * sessions and tells its owner by mail.
 *
 * <p>A code belongs to the app that asked for it ({@link DeviceProof}): it
 * is compared only for whoever brings the value its request was made with,
 * and only that app's tries are counted against it. A sign-up code is also
 * checked together with the password the sign-up was started with.
 *
 * <p>Everything that reads or changes what one address has (codes, the
 * password, the counts) takes that address's turn first, so a sign-in and a
 * reset of one account run one after the other (#504) and what is
 * counted for an address is exact.
 *
 * <p>Answers never say whether an address has an account: sign-up and
 * "forgot password" answer the same for every address and leave the same
 * trace, wrong codes are answered the same for every address, and a wrong
 * password and an unknown address are the same 401, after the same bcrypt
 * work.
 */
@Service
public class PasswordAuthService {

    private static final Logger log = LoggerFactory.getLogger(PasswordAuthService.class);

    static final String SIGN_UP = "SIGN_UP";
    static final String RESET = "RESET";
    static final Duration CODE_TTL = Duration.ofMinutes(15);
    /** Wrong tries one code takes; only the app that asked for it can make them. */
    static final int CODE_ATTEMPTS = 3;
    /** Codes one address may be sent in an hour and in a day, whoever asks. */
    static final int CODES_PER_HOUR = 5;
    static final int CODES_PER_DAY = 10;
    /** Of those, the share of one client. */
    static final int CODES_PER_HOUR_AND_CLIENT = 3;
    static final int CODES_PER_DAY_AND_CLIENT = 5;
    /** Failed password sign-ins of one client for one address before a pause. */
    static final int FAILURES_BEFORE_PAUSE = 10;
    static final Duration PAUSE = Duration.ofMinutes(15);
    /** Failed password sign-ins for one address in a day, whoever makes them, with none that worked in between. */
    static final int FAILURES_PER_DAY = 100;
    /** Of those, the share of one client. */
    static final int FAILURES_PER_DAY_AND_CLIENT = 30;
    /**
     * Failed password sign-ins of one client in an hour, over all addresses:
     * a list of addresses tried once or twice each never reaches a limit of
     * one address. High, since a mobile network shares one client address
     * among many people.
     */
    static final int FAILURES_PER_HOUR_OF_CLIENT = 60;
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Duration DAY = Duration.ofHours(24);
    /** First key of the advisory lock that gives one address its turn. */
    private static final int ADDRESS_LOCK = 9603;

    /** What a limit counts for. */
    private enum Whose { ADDRESS, ADDRESS_AND_CLIENT, CLIENT }

    /** Something counted over a window. */
    private record Limit(String name, Duration window, int max, Whose whose) {
    }

    private static final List<Limit> CODE_LIMITS = List.of(
            new Limit("codes-hour", HOUR, CODES_PER_HOUR, Whose.ADDRESS),
            new Limit("codes-day", DAY, CODES_PER_DAY, Whose.ADDRESS),
            new Limit("codes-hour-client", HOUR, CODES_PER_HOUR_AND_CLIENT, Whose.ADDRESS_AND_CLIENT),
            new Limit("codes-day-client", DAY, CODES_PER_DAY_AND_CLIENT, Whose.ADDRESS_AND_CLIENT));
    private static final List<Limit> PASSWORD_LIMITS = List.of(
            new Limit("password-client", PAUSE, FAILURES_BEFORE_PAUSE, Whose.ADDRESS_AND_CLIENT),
            new Limit("password-day-client", DAY, FAILURES_PER_DAY_AND_CLIENT, Whose.ADDRESS_AND_CLIENT),
            new Limit("password-day", DAY, FAILURES_PER_DAY, Whose.ADDRESS),
            new Limit("password-hour-of-client", HOUR, FAILURES_PER_HOUR_OF_CLIENT, Whose.CLIENT));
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
    private final SignInCounters counters;
    private final ClientAddress clients;
    private final TransactionTemplate transactions;

    private MailBudget mailBudget;
    private Runnable beforeHashing = () -> { };
    private Runnable beforeSettling = () -> { };

    public PasswordAuthService(JdbcClient jdbc, AppUserRepository users, SessionService sessions, Mailer mailer,
                               MailProperties mail, SignInCounters counters, ClientAddress clients,
                               PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.users = users;
        this.sessions = sessions;
        this.mailer = mailer;
        this.mailBudget = new MailBudget(mail.codesPerHour(), mail.codesPerDay());
        this.counters = counters;
        this.clients = clients;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * Mails a code that finishes signing up; nothing else happens until it comes back.
     *
     * <p>In three steps, like {@link #signIn}: the hashing holds neither a
     * database connection nor the address's turn. A request the limits refuse
     * is refused before the hash, at the same speed for every address.
     *
     * @param challenge what ties the code to the app that asks, see {@link DeviceProof}
     */
    public void signUp(String rawEmail, String password, String challenge, String language) {
        requireMail();
        String email = normalise(rawEmail);
        checkPassword(password);
        String client = client();
        transactions.executeWithoutResult(status -> codePause(email, client, Instant.now()).ifPresent(pause -> {
            throw pause;
        }));
        // Hashed on every path from here, so every address is answered at the same speed.
        beforeHashing.run();
        String passwordHash = encoder.encode(password);
        transactions.executeWithoutResult(status -> {
            Instant now = Instant.now();
            takeTurn(email);
            // Counted in the address's turn, so requests made at once cannot slip past the limit.
            countCode(email, client, now);
            Optional<AppUser> existing = users.findByEmail(email);
            boolean hasAccount = existing.isPresent() && existing.get().isEmailVerified();
            if (hasAccount) {
                // Says so to the owner of the address only, never to the caller.
                // A stand-in is stored where no code is mailed.
                record(email, SIGN_UP, standIn(), null, challenge, now);
                if (takeMail(now, true)) {
                    send(null, email, CodeMails.alreadyRegistered(language));
                }
                return;
            }
            if (!takeMail(now, false)) {
                // No mail, so no code either: only what was mailed can be redeemed.
                record(email, SIGN_UP, standIn(), null, challenge, now);
                return;
            }
            String code = newCode();
            long id = record(email, SIGN_UP, code, passwordHash, challenge, now);
            send(id, email, CodeMails.signUp(language, code));
        });
    }

    /**
     * Finishes signing up with the mailed code: makes the account.
     *
     * @param password the password the sign-up was started with; the code
     *                 counts only together with it
     * @param verifier the value the sign-up's challenge was made from
     */
    @Transactional(noRollbackFor = PasswordAuthException.class)
    public SessionService.Session verify(String rawEmail, String code, String password, String verifier) {
        requireMail();
        String email = normalise(rawEmail);
        Instant now = Instant.now();
        takeTurn(email);
        PendingCode pending = claim(email, SIGN_UP, code, password, verifier, now);
        Optional<AppUser> existing = users.findByEmail(email);
        AppUser user;
        boolean created = false;
        if (existing.isPresent()) {
            user = existing.get();
            if (user.getAuthSubject() != null) {
                // An account that came into being since the code was asked
                // for, or one made by a provider that never checked the
                // address. Signing up does not put a password on an account
                // that exists, and does not hand one over on an address
                // match (CurrentUserService); the person signs in the way
                // they began.
                throw new PasswordAuthException(HttpStatus.CONFLICT, ProblemCode.ACCOUNT_CONFLICT,
                        "An account already uses this address. Sign in the way you first did.");
            }
            // A row from before sign-in existed: the proven address claims it.
            user.setAuthSubject(subject(email));
            user.setAuthIssuer(ISSUER);
            user.setEmailVerified(true);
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
        setPassword(user.getId(), pending.passwordHash(), now);
        return created ? sessions.startNew(user, now) : sessions.start(user, now);
    }

    /** An account's password as it stood when it was read; no hash for an address without one. */
    private record Credential(Long userId, String hash) {
    }

    /** How a sign-in ended, kept until its transaction has committed what it counted. */
    private record SignedIn(SessionService.Session session, PasswordAuthException refusal) {
    }

    /**
     * Signs in with an address and its password.
     *
     * <p>In three steps, so that the hashing holds neither a database
     * connection nor the address's turn: read what to compare with, compare,
     * and then settle the outcome in the address's turn. There the password
     * is read once more: one that was replaced while this sign-in was on its
     * way no longer signs anybody in (#504).
     */
    public SessionService.Session signIn(String rawEmail, String password) {
        String email = normalise(rawEmail);
        String client = client();
        Credential credential = transactions.execute(status -> {
            passwordPause(email, client, Instant.now()).ifPresent(pause -> {
                throw pause;
            });
            return credential(email);
        });
        beforeHashing.run();
        boolean matches = encoder.matches(password == null ? "" : password,
                credential.hash() != null ? credential.hash() : dummyHash);
        beforeSettling.run();
        SignedIn outcome = transactions.execute(status -> {
            Instant now = Instant.now();
            takeTurn(email);
            // Counted in the address's turn, so tries made at once cannot slip past the pause.
            Optional<PasswordAuthException> pause = passwordPause(email, client, now);
            if (pause.isPresent()) {
                return new SignedIn(null, pause.get());
            }
            if (credential.hash() == null || !matches || !credential.equals(credential(email))) {
                count(PASSWORD_LIMITS, email, client, now);
                return new SignedIn(null, invalidCredentials());
            }
            counters.clear(keysOfAddress(PASSWORD_LIMITS, email, client));
            AppUser account = users.findById(credential.userId()).orElseThrow(PasswordAuthService::invalidCredentials);
            account.setLastLoginAt(now);
            return new SignedIn(sessions.start(users.save(account), now), null);
        });
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
        return outcome.session();
    }

    /**
     * Mails a code to set a new password, if the address has an account. Always quiet about which.
     *
     * @param challenge what ties the code to the app that asks, see {@link DeviceProof}
     */
    @Transactional
    public void requestReset(String rawEmail, String challenge, String language) {
        requireMail();
        String email = normalise(rawEmail);
        Instant now = Instant.now();
        takeTurn(email);
        countCode(email, client(), now);
        Optional<AppUser> user = users.findByEmail(email).filter(AppUser::isEmailVerified);
        if (user.isEmpty() || !takeMail(now, true)) {
            // A stand-in is stored where no code is mailed.
            record(email, RESET, standIn(), null, challenge, now);
            return;
        }
        String code = newCode();
        long id = record(email, RESET, code, null, challenge, now);
        send(id, email, CodeMails.reset(language, code));
    }

    /**
     * Sets a new password with the mailed code and signs in. Every other
     * session of the account ends: whoever knew the old password is out. The
     * owner of the address is told by mail. Also how an Apple or Google
     * account gets a password.
     *
     * @param verifier the value the request's challenge was made from
     */
    @Transactional(noRollbackFor = PasswordAuthException.class)
    public SessionService.Session reset(String rawEmail, String code, String password, String verifier,
                                        String language) {
        requireMail();
        String email = normalise(rawEmail);
        checkPassword(password);
        Instant now = Instant.now();
        takeTurn(email);
        claim(email, RESET, code, null, verifier, now);
        AppUser user = users.findByEmail(email).filter(AppUser::isEmailVerified)
                .orElseThrow(PasswordAuthService::invalidCode);
        setPassword(user.getId(), encoder.encode(password), now);
        sessions.revokeAllFor(user.getId(), "password reset");
        counters.clear(keysOfAddress(PASSWORD_LIMITS, email, client()));
        // Told whatever the ceiling on mails says: it is the owner's only way to learn of it.
        mailBudget.take(now, true);
        send(null, email, CodeMails.passwordChanged(language));
        user.setLastLoginAt(now);
        return sessions.start(users.save(user), now);
    }

    /**
     * Clears out codes past their time, nightly with the session cleanup.
     * Apart from the counters, so that neither cleanup holds rows of one
     * while it waits for the other that a request holds the other way round.
     */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${watch-guru.auth.session.cleanup-cron:0 15 4 * * *}")
    public int purgeExpiredCodes() {
        Instant now = Instant.now();
        return jdbc.sql("DELETE FROM email_code WHERE expires_at < ?")
                .param(Timestamp.from(now.minus(Duration.ofHours(1)))).update();
    }

    /** Clears out the counters whose window is over, every hour: the shortest is a quarter of one. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${watch-guru.auth.counter-cleanup-cron:0 25 * * * *}")
    public int purgeCounters() {
        return counters.purge(Instant.now());
    }

    // -- codes --------------------------------------------------------------

    private record PendingCode(long id, String salt, String codeHash, String passwordHash, int attempts) {
    }

    /**
     * The code this is, among those the presenting app asked for; spent once
     * right, and every other code of that purpose for the address with it.
     *
     * <p>Only the codes whose challenge fits the verifier are looked at. An
     * app that asked more than once may bring any of its codes that are
     * still good. A wrong try is counted against each of them it was
     * compared with. Where the app has no code waiting there is nothing to
     * compare and nothing is counted, so nobody can use up the tries of a
     * code somebody else asked for.
     *
     * @param password the sign-up's password; null for a reset, which brings
     *                 its own new one
     */
    private PendingCode claim(String email, String purpose, String code, String password, String verifier,
                              Instant now) {
        if (verifier == null || !verifier.matches(DeviceProof.VERIFIER_PATTERN)) {
            throw invalidCode();
        }
        List<PendingCode> mine = jdbc.sql("""
                        SELECT id, salt, code_hash, password_hash, attempts FROM email_code
                        WHERE email = ? AND purpose = ? AND challenge = ? AND expires_at > ?
                        ORDER BY created_at DESC, id DESC FOR UPDATE""")
                .params(email, purpose, DeviceProof.challengeOf(verifier), Timestamp.from(now))
                .query((rs, i) -> new PendingCode(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5)))
                .list();
        if (mine.isEmpty()) {
            throw invalidCode();
        }
        List<PendingCode> open = mine.stream().filter(pending -> pending.attempts() < CODE_ATTEMPTS).toList();
        if (open.isEmpty()) {
            throw new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, ProblemCode.TOO_MANY_ATTEMPTS,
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
                return pending;
            }
        }
        for (PendingCode pending : open) {
            jdbc.sql("UPDATE email_code SET attempts = attempts + 1 WHERE id = ?").param(pending.id()).update();
        }
        throw invalidCode();
    }

    /**
     * Counts a code for the address, or refuses when it has had its share:
     * for the hour or the day, from anybody or from this client. The same for
     * every address, with or without an account.
     */
    private void countCode(String email, String client, Instant now) {
        codePause(email, client, now).ifPresent(pause -> {
            throw pause;
        });
        count(CODE_LIMITS, email, client, now);
    }

    /** The refusal for a request for a code while the address, or this client for it, has had its share. */
    private Optional<PasswordAuthException> codePause(String email, String client, Instant now) {
        return waitFor(CODE_LIMITS, email, client, now)
                .map(wait -> new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, ProblemCode.TOO_MANY_CODES,
                        "Too many codes were sent to this address. Try again later.", wait));
    }

    // -- counts -------------------------------------------------------------

    /**
     * Gives the address its turn: whatever else reads or changes what the
     * address has waits until this transaction ends. Taken before anything
     * else is locked, in every path, so the order is always the same.
     */
    private void takeTurn(String email) {
        jdbc.sql("SELECT pg_advisory_xact_lock(?, hashtext(?))").params(ADDRESS_LOCK, email)
                .query((rs, i) -> 0).list();
    }

    /** Who asks, as far as an address tells: callers without a request share one. */
    private String client() {
        return clients.ofCurrentRequest().orElse("none");
    }

    private String key(Limit limit, String email, String client) {
        return counters.key(limit.name(), switch (limit.whose()) {
            case ADDRESS -> email;
            case ADDRESS_AND_CLIENT -> email + "|" + client;
            case CLIENT -> client;
        });
    }

    /**
     * The counters a sign-in that worked, or a reset, clears: those of its
     * address. What the client did to other addresses stays counted, or one
     * account of one's own would buy a new allowance.
     */
    private List<String> keysOfAddress(List<Limit> limits, String email, String client) {
        return limits.stream().filter(limit -> limit.whose() != Whose.CLIENT).map(limit -> key(limit, email, client)).toList();
    }

    /** How long until all of the limits have room again; empty when they have it now. */
    private Optional<Duration> waitFor(List<Limit> limits, String email, String client, Instant now) {
        Duration longest = null;
        for (Limit limit : limits) {
            SignInCounters.Count count = counters.read(key(limit, email, client), limit.window(), now);
            if (count.hits() >= limit.max()) {
                Duration left = count.left(limit.window(), now);
                longest = longest == null || left.compareTo(longest) > 0 ? left : longest;
            }
        }
        return Optional.ofNullable(longest);
    }

    private void count(List<Limit> limits, String email, String client, Instant now) {
        for (Limit limit : limits) {
            String key = key(limit, email, client);
            if (counters.hit(key, limit.window(), now).hits() == limit.max()) {
                // Once, when it is reached, and with the start of the counter's
                // key rather than the address: enough to follow one case.
                if (limit.whose() == Whose.CLIENT) {
                    // Without the key: it would follow one network address through all it does.
                    log.info("Sign-in limit {} reached by one client", limit.name());
                } else if (limit.whose() == Whose.ADDRESS_AND_CLIENT) {
                    log.info("Sign-in limit {} reached by one client (counter {})", limit.name(), key.substring(0, 12));
                } else {
                    log.warn("Sign-in limit {} reached for an address (counter {})", limit.name(), key.substring(0, 12));
                }
            }
        }
    }

    /** The refusal for a password sign-in while this client, or the address, is paused. */
    private Optional<PasswordAuthException> passwordPause(String email, String client, Instant now) {
        return waitFor(PASSWORD_LIMITS, email, client, now)
                .map(wait -> new PasswordAuthException(HttpStatus.TOO_MANY_REQUESTS, ProblemCode.TOO_MANY_ATTEMPTS,
                        "Too many tries. Try again later, or reset your password.", wait));
    }

    private long record(String email, String purpose, String code, String passwordHash, String challenge,
                        Instant now) {
        String salt = HexFormat.of().formatHex(randomBytes(16));
        return jdbc.sql("""
                        INSERT INTO email_code
                            (email, purpose, code_hash, salt, password_hash, challenge, expires_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(email, purpose, hash(salt, code), salt, passwordHash, challenge,
                        Timestamp.from(now.plus(CODE_TTL)), Timestamp.from(now))
                .query(Long.class).single();
    }

    /**
     * Takes one mail from the budget, or says that none is left.
     *
     * @param toAccount whether the address has a verified account
     */
    private boolean takeMail(Instant now, boolean toAccount) {
        if (mailBudget.take(now, toAccount)) {
            return true;
        }
        log.error("The budget for sign-in mails is spent; not mailing until it renews"
                + " (watch-guru.mail.codes-per-hour, codes-per-day)");
        return false;
    }

    /**
     * Sends once the code is stored, off the request: the answer is the same
     * 202 at the same speed for every address, and whether or not the
     * provider is up. A mail the provider refuses takes its code with it:
     * the row becomes a stand-in, as everywhere else where no code is
     * mailed, so only a code that was mailed can be redeemed and the answers
     * to tries stay the same. The person asks for a new one.
     *
     * @param codeId the stored code this mail carries, or null when it carries none
     */
    private void send(Long codeId, String email, CodeMails.Mail mail) {
        Runnable delivery = () -> {
            try {
                mailer.send(email, mail.subject(), mail.text());
            } catch (RuntimeException e) {
                log.warn("Could not send a sign-in mail: {}", e.getMessage());
                if (codeId != null) {
                    spoil(codeId);
                }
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

    /** Turns a code whose mail was not sent into a stand-in: it stays, and nothing matches it. */
    private void spoil(long codeId) {
        try {
            String salt = HexFormat.of().formatHex(randomBytes(16));
            jdbc.sql("UPDATE email_code SET salt = ?, code_hash = ?, password_hash = NULL WHERE id = ?")
                    .params(salt, hash(salt, standIn()), codeId).update();
        } catch (RuntimeException e) {
            log.warn("Could not spoil a code whose mail was not sent: {}", e.getMessage());
        }
    }

    /** Tests set their own ceiling. */
    void useMailBudget(MailBudget budget) {
        this.mailBudget = budget;
    }

    /** Tests look around at the moment a sign-in or sign-up is about to hash a password. */
    void beforeHashing(Runnable hook) {
        this.beforeHashing = hook;
    }

    /** Tests put something between a password being found right and the sign-in being settled. */
    void beforeSettling(Runnable hook) {
        this.beforeSettling = hook;
    }

    /** Tests send in line, to read the mail at once. */
    void useMailExecutor(Executor executor) {
        this.mailExecutor = executor;
    }

    // -- passwords ----------------------------------------------------------

    /** What a sign-in for the address is compared with. */
    private Credential credential(String email) {
        return jdbc.sql("""
                        SELECT u.id, c.password_hash FROM app_user u
                        JOIN password_credential c ON c.user_id = u.id
                        WHERE u.email = ? AND u.email_verified""")
                .param(email)
                .query((rs, i) -> new Credential(rs.getLong(1), rs.getString(2)))
                .optional().orElseGet(() -> new Credential(null, null));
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
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, ProblemCode.WEAK_PASSWORD,
                    "Use at least " + MIN_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, ProblemCode.WEAK_PASSWORD,
                    "That password is too long. Use up to 64 characters.");
        }
    }

    // -- helpers ------------------------------------------------------------

    static String normalise(String email) {
        String normalised = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (normalised.length() > 320 || !EMAIL.matcher(normalised).matches()) {
            throw new PasswordAuthException(HttpStatus.BAD_REQUEST, ProblemCode.INVALID_EMAIL,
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
            throw new PasswordAuthException(HttpStatus.NOT_FOUND, ProblemCode.NOT_AVAILABLE,
                    "Signing up with email is not available.");
        }
    }

    /**
     * How many sign-in mails may go out in an hour and in a day. Mails to
     * addresses without an account may use four fifths of it, so the rest is
     * always there for people who have one. In memory; a restart renews it.
     */
    static final class MailBudget {
        private final int perHour;
        private final int perDay;
        private long hour = -1;
        private long day = -1;
        private int sentThisHour;
        private int sentToday;
        private int otherThisHour;
        private int otherToday;

        MailBudget(int perHour, int perDay) {
            this.perHour = perHour;
            this.perDay = perDay;
        }

        /** @param toAccount whether the address has a verified account */
        synchronized boolean take(Instant now, boolean toAccount) {
            long thisHour = now.getEpochSecond() / 3600;
            long today = now.getEpochSecond() / 86_400;
            if (thisHour != hour) {
                hour = thisHour;
                sentThisHour = 0;
                otherThisHour = 0;
            }
            if (today != day) {
                day = today;
                sentToday = 0;
                otherToday = 0;
            }
            if (sentThisHour >= perHour || sentToday >= perDay) {
                return false;
            }
            if (!toAccount && (otherThisHour >= shareForOthers(perHour) || otherToday >= shareForOthers(perDay))) {
                return false;
            }
            sentThisHour++;
            sentToday++;
            if (!toAccount) {
                otherThisHour++;
                otherToday++;
            }
            return true;
        }

        private static int shareForOthers(int limit) {
            return Math.max(1, limit - limit / 5);
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static String hash(String salt, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((salt + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PasswordAuthException invalidCredentials() {
        return new PasswordAuthException(HttpStatus.UNAUTHORIZED, ProblemCode.INVALID_CREDENTIALS,
                "That email and password don't match.");
    }

    private static PasswordAuthException invalidCode() {
        return new PasswordAuthException(HttpStatus.BAD_REQUEST, ProblemCode.INVALID_CODE,
                "That code isn't right or has expired.");
    }
}
