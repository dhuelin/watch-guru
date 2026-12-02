package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Profiles, follows, blocks and reports (#90), end to end against Postgres.
 *
 * <p>What is pinned is who can see whom: the visibility settings, the single
 * 404 for everything a caller may not know about, and blocks working both
 * ways.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class SocialOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    private String alice;
    private String bob;
    private String carol;
    private String aliceHandle;
    private String bobHandle;
    private String carolHandle;
    private String seed;

    @BeforeEach
    void setUp() {
        seed = Long.toString(System.nanoTime() % 100_000_000L, 36);
        alice = bearer("alice");
        bob = bearer("bob");
        carol = bearer("carol");
        aliceHandle = "alice_" + seed;
        bobHandle = "bob_" + seed;
        carolHandle = "carol_" + seed;
    }

    private String bearer(String who) {
        AppUser user = users.save(new AppUser(who + "-" + seed + "@example.com", who + " Legal-Name"));
        return "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    private ResultActions profile(String bearer, String handle, String name, String visibility) throws Exception {
        return mvc.perform(put("/api/v1/social/me")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"handle":"%s","name":"%s","visibility":"%s","acceptedGuidelinesVersion":1}"""
                        .formatted(handle, name, visibility)));
    }

    private ResultActions as(String bearer, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer));
    }

    @Test
    @DisplayName("an account has no social presence until it makes a profile, and cannot act before that")
    void optIn() throws Exception {
        as(alice, get("/api/v1/social/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.guidelinesVersion").value(1))
                .andExpect(jsonPath("$.profile").doesNotExist());

        as(alice, get("/api/v1/social/users").param("query", "bo"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.PROFILE_REQUIRED));

        // Bob has an account but no profile: nobody can find him.
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        as(alice, get("/api/v1/social/users").param("query", "bob_" + seed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("a profile needs the guidelines accepted, a valid handle, and one nobody else holds")
    void creatingAProfile() throws Exception {
        mvc.perform(put("/api/v1/social/me")
                        .header(HttpHeaders.AUTHORIZATION, alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"handle":"%s","name":"Alice","visibility":"EVERYONE"}""".formatted(aliceHandle)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.GUIDELINES_REQUIRED));

        profile(alice, "a", "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_INVALID));
        profile(alice, "admin", "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED));
        profile(alice, "f4ggot_" + seed, "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED));

        profile(alice, "@" + aliceHandle.toUpperCase(), "  Alice \\n  Liddell ", "APPROVED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handle").value(aliceHandle))
                .andExpect(jsonPath("$.name").value("Alice Liddell"))
                .andExpect(jsonPath("$.visibility").value("APPROVED"))
                .andExpect(jsonPath("$.guidelinesAccepted").value(true));

        profile(bob, aliceHandle, "Bob", "EVERYONE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_TAKEN));

        // Editing later does not need the guidelines sent again.
        mvc.perform(put("/api/v1/social/me")
                        .header(HttpHeaders.AUTHORIZATION, alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"handle":"%s","name":"Al","visibility":"EVERYONE"}""".formatted(aliceHandle)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Al"));
    }

    @Test
    @DisplayName("following an open profile is immediate; an approval profile gets a request it can accept")
    void followingAndRequests() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "APPROVED").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());

        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow"))
                .andExpect(jsonPath("$.followState").value("FOLLOWING"));
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"))
                .andExpect(jsonPath("$.followState").value("REQUESTED"));
        as(carol, put("/api/v1/social/users/" + bobHandle + "/follow"))
                .andExpect(jsonPath("$.followState").value("REQUESTED"));

        // Alice sees Bob follows her, and that his lists are closed to her.
        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.followState").value("REQUESTED"))
                .andExpect(jsonPath("$.followsYou").value(true))
                .andExpect(jsonPath("$.requiresApproval").value(true))
                .andExpect(jsonPath("$.connectionsVisible").value(false));
        as(alice, get("/api/v1/social/users/" + bobHandle + "/followers"))
                .andExpect(status().isForbidden());

        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.pendingRequests").value(2));
        as(bob, get("/api/v1/social/requests"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].handle").value(carolHandle));

        as(bob, post("/api/v1/social/requests/" + aliceHandle + "/accept")).andExpect(status().isNoContent());
        as(bob, delete("/api/v1/social/requests/" + carolHandle)).andExpect(status().isNoContent());

        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.followState").value("FOLLOWING"))
                .andExpect(jsonPath("$.connectionsVisible").value(true))
                .andExpect(jsonPath("$.followers").value(1));
        as(carol, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.followState").value("NONE"));
        as(alice, get("/api/v1/social/users/" + bobHandle + "/followers"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(aliceHandle))
                .andExpect(jsonPath("$[0].isYou").value(true));

        // Following twice does not turn an accepted follow back into a request.
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"))
                .andExpect(jsonPath("$.followState").value("FOLLOWING"));

        // Bob removes Alice as a follower without blocking her.
        as(bob, delete("/api/v1/social/followers/" + aliceHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.followState").value("NONE"));
    }

    @Test
    @DisplayName("opening a profile to everyone accepts the requests that were waiting")
    void openingUpAcceptsRequests() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "APPROVED").andExpect(status().isOk());
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"));

        profile(bob, bobHandle, "Bob", "EVERYONE")
                .andExpect(jsonPath("$.pendingRequests").value(0))
                .andExpect(jsonPath("$.followers").value(1));
    }

    @Test
    @DisplayName("only me hides a profile completely: the same 404 as a handle that does not exist")
    void onlyMe() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"));

        profile(bob, bobHandle, "Bob", "ONLY_ME").andExpect(status().isOk());

        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(SocialException.USER_NOT_FOUND));
        as(alice, get("/api/v1/social/users/nobody_" + seed))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(SocialException.USER_NOT_FOUND));
        as(alice, get("/api/v1/social/users").param("query", bobHandle))
                .andExpect(jsonPath("$", hasSize(0)));
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow")).andExpect(status().isNotFound());

        // Not in Alice's following list either, nor counted, for anybody else.
        // Alice and Bob themselves still see the follow.
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(carol, get("/api/v1/social/users/" + aliceHandle))
                .andExpect(jsonPath("$.following").value(0));
        as(carol, get("/api/v1/social/users/" + aliceHandle + "/following"))
                .andExpect(jsonPath("$", hasSize(0)));
        as(alice, get("/api/v1/social/me"))
                .andExpect(jsonPath("$.profile.following").value(1));
        as(bob, get("/api/v1/social/me"))
                .andExpect(jsonPath("$.profile.followers").value(1));

        // Alice can still undo her follow.
        as(alice, delete("/api/v1/social/users/" + bobHandle + "/follow")).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/me"))
                .andExpect(jsonPath("$.profile.followers").value(0));
    }

    @Test
    @DisplayName("a block ends every follow, and hides both people from each other until lifted")
    void blocking() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"));
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow"));

        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM follow f
                        JOIN social_profile a ON a.user_id = f.follower_id
                        JOIN social_profile b ON b.user_id = f.followee_id
                        WHERE a.handle IN (?, ?) AND b.handle IN (?, ?)""",
                Integer.class, aliceHandle, bobHandle, aliceHandle, bobHandle)).isZero();

        for (String[] pair : new String[][]{{alice, bobHandle}, {bob, aliceHandle}}) {
            as(pair[0], get("/api/v1/social/users/" + pair[1])).andExpect(status().isNotFound());
            as(pair[0], put("/api/v1/social/users/" + pair[1] + "/follow")).andExpect(status().isNotFound());
            as(pair[0], get("/api/v1/social/users").param("query", pair[1])).andExpect(jsonPath("$", hasSize(0)));
        }

        as(alice, get("/api/v1/social/blocks"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(bobHandle));

        as(alice, delete("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/users/" + aliceHandle)).andExpect(status().isOk())
                .andExpect(jsonPath("$.followState").value("NONE"));
    }

    @Test
    @DisplayName("a report is stored with what the profile said at the time, for the moderators")
    void reporting() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());

        mvc.perform(post("/api/v1/social/users/" + bobHandle + "/report")
                        .header(HttpHeaders.AUTHORIZATION, alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"IMPERSONATION","note":"  Pretends to be staff  "}"""))
                .andExpect(status().isNoContent());
        profile(bob, bobHandle, "Robert", "EVERYONE").andExpect(status().isOk());

        var row = jdbc.queryForMap("SELECT reason, note, reported_handle, reported_name, resolved_at "
                + "FROM user_report WHERE reported_handle = ?", bobHandle);
        assertThat(row.get("reason")).isEqualTo("IMPERSONATION");
        assertThat(row.get("note")).isEqualTo("Pretends to be staff");
        assertThat(row.get("reported_name")).isEqualTo("Bob");
        assertThat(row.get("resolved_at")).isNull();

        // Reporting again while the first is open adds nothing.
        mvc.perform(post("/api/v1/social/users/" + bobHandle + "/report")
                        .header(HttpHeaders.AUTHORIZATION, alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_report WHERE reported_handle = ?",
                Integer.class, bobHandle)).isEqualTo(1);

        // An only-me profile nobody is connected to cannot be probed by
        // reporting a guessed handle.
        profile(carol, carolHandle, "Carol", "ONLY_ME").andExpect(status().isOk());
        mvc.perform(post("/api/v1/social/users/" + carolHandle + "/report")
                        .header(HttpHeaders.AUTHORIZATION, alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isNotFound());
    }

    private void sanction(String handle, String column) {
        jdbc.update("INSERT INTO social_sanction (user_id, " + column + ", created_at) "
                + "SELECT user_id, now(), now() FROM social_profile WHERE handle = ?", handle);
    }

    @Test
    @DisplayName("a moderator-hidden user disappears for everybody else and cannot reach anybody")
    void hiddenByModerator() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        sanction(bobHandle, "hidden_at");

        as(alice, get("/api/v1/social/users/" + bobHandle)).andExpect(status().isNotFound());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.hidden").value(true));
        for (var request : new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[]{
                put("/api/v1/social/users/" + aliceHandle + "/follow"),
                get("/api/v1/social/users/" + aliceHandle),
                get("/api/v1/social/users").param("query", "alice")}) {
            as(bob, request).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(SocialException.HIDDEN));
        }
        // His own lists still open, and he can still leave.
        as(bob, get("/api/v1/social/users/" + bobHandle + "/followers")).andExpect(status().isOk());
        as(bob, delete("/api/v1/social/me")).andExpect(status().isNoContent());

        // Coming back under another handle does not lift it.
        String newHandle = "bobby_" + seed;
        profile(bob, newHandle, "Bobby", "EVERYONE").andExpect(status().isOk());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.hidden").value(true));
        as(alice, get("/api/v1/social/users/" + newHandle)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a banned user cannot make a profile")
    void banned() throws Exception {
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        sanction(bobHandle, "banned_at");
        as(bob, delete("/api/v1/social/me")).andExpect(status().isNoContent());
        profile(bob, bobHandle, "Bob", "EVERYONE")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SocialException.BANNED));
    }

    @Test
    @DisplayName("an only-me user who asks to follow can be opened, blocked and reported, not followed back")
    void onlyMeFollowerCanBeBlocked() throws Exception {
        profile(alice, aliceHandle, "Alice", "APPROVED").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "ONLY_ME").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());

        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canFollow").value(false))
                .andExpect(jsonPath("$.connectionsVisible").value(false))
                .andExpect(jsonPath("$.followers").value(0));
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow")).andExpect(status().isNotFound());
        // Carol has nothing to do with Bob and still cannot see him.
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(carol, get("/api/v1/social/users/" + bobHandle)).andExpect(status().isNotFound());

        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/requests")).andExpect(jsonPath("$", hasSize(0)));
        as(alice, get("/api/v1/social/users/" + bobHandle)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("names and handles that pass for the app or its staff are refused")
    void impersonation() throws Exception {
        profile(alice, "watch_guru_help", "Alice", "EVERYONE")
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED));
        profile(alice, aliceHandle, "Watch Guru Support", "EVERYONE")
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED));
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
    }

    @Test
    @DisplayName("leaving deletes the profile and its follows, frees the handle, and keeps the account")
    void leaving() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow"));

        as(alice, delete("/api/v1/social/me")).andExpect(status().isNoContent());

        as(alice, get("/api/v1/social/me")).andExpect(jsonPath("$.profile").doesNotExist());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.following").value(0));
        profile(carol, aliceHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(alice, get("/api/v1/me")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("search matches the start of a handle or a name, exact handle first, never the caller")
    void search() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bobby Tables", "APPROVED").andExpect(status().isOk());

        as(alice, get("/api/v1/social/users").param("query", "@" + bobHandle.toUpperCase()))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(bobHandle))
                .andExpect(jsonPath("$[0].requiresApproval").value(true));
        as(alice, get("/api/v1/social/users").param("query", "a"))
                .andExpect(jsonPath("$", hasSize(0)));
        as(alice, get("/api/v1/social/users").param("query", aliceHandle))
                .andExpect(jsonPath("$", hasSize(0)));
        // LIKE wildcards in the query are literal.
        as(alice, get("/api/v1/social/users").param("query", "%%"))
                .andExpect(jsonPath("$", hasSize(0)));
    }

    // ---- watching (step 2) --------------------------------------------------

    private ResultActions sharing(String bearer, String handle, String name, boolean share) throws Exception {
        return mvc.perform(put("/api/v1/social/me")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"handle":"%s","name":"%s","visibility":"EVERYONE","shareWatching":%s,"acceptedGuidelinesVersion":1}"""
                        .formatted(handle, name, share)));
    }

    private long title(String name, String type, boolean adult) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                        VALUES (?, ?, ?, ?) RETURNING id""",
                Long.class, System.nanoTime() % 1_000_000_000L, type, name, adult);
    }

    private long episode(long seriesId, int number) {
        Long season = jdbc.queryForList("SELECT id FROM season WHERE title_id = ?", Long.class, seriesId)
                .stream().findFirst().orElseGet(() -> jdbc.queryForObject(
                        "INSERT INTO season (title_id, season_number) VALUES (?, 1) RETURNING id", Long.class, seriesId));
        return jdbc.queryForObject("""
                        INSERT INTO episode (season_id, title_id, season_number, episode_number, name)
                        VALUES (?, ?, 1, ?, ?) RETURNING id""",
                Long.class, season, seriesId, number, "Episode " + number);
    }

    /** A viewing logged now (or {@code loggedAgo} ago), watched {@code watchedAgo} ago. */
    private void watched(String handle, long titleId, Long episodeId, java.time.Duration watchedAgo,
                         String origin, java.time.Duration loggedAgo) {
        jdbc.update("""
                        INSERT INTO watch_event (user_id, title_id, episode_id, watched_at, origin, created_at)
                        SELECT user_id, ?, ?, ?, ?, ? FROM social_profile WHERE handle = ?""",
                titleId, episodeId, java.sql.Timestamp.from(Instant.now().minus(watchedAgo)), origin,
                java.sql.Timestamp.from(Instant.now().minus(loggedAgo)), handle);
    }

    private void watched(String handle, long titleId, Long episodeId, java.time.Duration watchedAgo) {
        watched(handle, titleId, episodeId, watchedAgo, "MANUAL", java.time.Duration.ZERO);
    }

    @Test
    @DisplayName("nothing anyone watches is shared until they turn sharing on, and then only what they log after")
    void sharingIsOptIn() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk())
                .andExpect(jsonPath("$.shareWatching").value(false));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Heat " + seed, "MOVIE", false);

        watched(aliceHandle, film, null, java.time.Duration.ofHours(2), "MANUAL", java.time.Duration.ofHours(1));
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        as(bob, get("/api/v1/social/users/" + aliceHandle)).andExpect(jsonPath("$.watchingVisible").value(false));

        sharing(alice, aliceHandle, "Alice", true).andExpect(jsonPath("$.shareWatching").value(true));
        // Logged before sharing was turned on: still private.
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));

        watched(aliceHandle, film, null, java.time.Duration.ofMinutes(5));
        as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].handle").value(aliceHandle))
                .andExpect(jsonPath("$.items[0].title").value("Heat " + seed))
                .andExpect(jsonPath("$.items[0].episodeCount").value(0))
                .andExpect(jsonPath("$.next").doesNotExist());
        as(bob, get("/api/v1/social/users/" + aliceHandle)).andExpect(jsonPath("$.watchingVisible").value(true));
        as(bob, get("/api/v1/social/users/" + aliceHandle + "/watching")).andExpect(jsonPath("$.items", hasSize(1)));

        // Saving the profile without the setting leaves it alone.
        profile(alice, aliceHandle, "Alice A.", "EVERYONE").andExpect(jsonPath("$.shareWatching").value(true));

        // Off again: gone from the feed.
        sharing(alice, aliceHandle, "Alice", false).andExpect(status().isOk());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("the feed groups a run of episodes and leaves out imports, adult titles, old and future viewings")
    void whatTheFeedShows() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());

        long series = title("Severance " + seed, "TV_SERIES", false);
        long film = title("Film " + seed, "MOVIE", false);
        watched(aliceHandle, series, episode(series, 1), java.time.Duration.ofHours(5));
        watched(aliceHandle, series, episode(series, 2), java.time.Duration.ofHours(4));
        watched(aliceHandle, series, episode(series, 3), java.time.Duration.ofHours(3));
        watched(aliceHandle, film, null, java.time.Duration.ofHours(1));
        watched(aliceHandle, film, null, java.time.Duration.ofHours(6), "FILE_IMPORT", java.time.Duration.ZERO);
        watched(aliceHandle, title("Adult " + seed, "MOVIE", true), null, java.time.Duration.ofHours(2));
        watched(aliceHandle, film, null, java.time.Duration.ofDays(40));
        watched(aliceHandle, film, null, java.time.Duration.ofHours(-5));

        as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].title").value("Film " + seed))
                .andExpect(jsonPath("$.items[1].title").value("Severance " + seed))
                .andExpect(jsonPath("$.items[1].episodeCount").value(3))
                .andExpect(jsonPath("$.items[1].episodeCode").value("S01E03"));

        // Her own view of it is what her followers see.
        as(alice, get("/api/v1/social/users/" + aliceHandle + "/watching")).andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    @DisplayName("only approved followers see it: not a pending request, not a stranger, not after a block")
    void whoSeesIt() throws Exception {
        profile(alice, aliceHandle, "Alice", "APPROVED").andExpect(status().isOk());
        mvc.perform(put("/api/v1/social/me")
                .header(HttpHeaders.AUTHORIZATION, alice)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"handle":"%s","name":"Alice","visibility":"APPROVED","shareWatching":true,"acceptedGuidelinesVersion":1}"""
                        .formatted(aliceHandle))).andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        watched(aliceHandle, title("Film " + seed, "MOVIE", false), null, java.time.Duration.ofHours(1));

        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        as(carol, get("/api/v1/social/users/" + aliceHandle + "/watching")).andExpect(jsonPath("$.items", hasSize(0)));

        as(alice, post("/api/v1/social/requests/" + bobHandle + "/accept")).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(1)));

        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        as(bob, get("/api/v1/social/users/" + aliceHandle + "/watching")).andExpect(status().isNotFound());
    }
}
