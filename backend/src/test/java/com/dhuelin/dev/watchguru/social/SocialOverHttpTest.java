package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.support.TestIds;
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
                        {"handle":"%s","name":"%s","visibility":"%s","acceptedGuidelinesVersion":2}"""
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
                .andExpect(jsonPath("$.guidelinesVersion").value(2))
                .andExpect(jsonPath("$.profile").doesNotExist());

        as(alice, get("/api/v1/social/users").param("query", "bo"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.PROFILE_REQUIRED.wire()));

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
                .andExpect(jsonPath("$.code").value(SocialException.GUIDELINES_REQUIRED.wire()));

        profile(alice, "a", "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_INVALID.wire()));
        profile(alice, "admin", "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));
        profile(alice, "f4ggot_" + seed, "Alice", "EVERYONE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));

        profile(alice, "@" + aliceHandle.toUpperCase(), "  Alice \\n  Liddell ", "APPROVED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handle").value(aliceHandle))
                .andExpect(jsonPath("$.name").value("Alice Liddell"))
                .andExpect(jsonPath("$.visibility").value("APPROVED"))
                .andExpect(jsonPath("$.guidelinesAccepted").value(true));

        profile(bob, aliceHandle, "Bob", "EVERYONE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_TAKEN.wire()));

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
                .andExpect(jsonPath("$.code").value(SocialException.USER_NOT_FOUND.wire()));
        as(alice, get("/api/v1/social/users/nobody_" + seed))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(SocialException.USER_NOT_FOUND.wire()));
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
                    .andExpect(jsonPath("$.code").value(SocialException.HIDDEN.wire()));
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
                .andExpect(jsonPath("$.code").value(SocialException.BANNED.wire()));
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
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));
        profile(alice, aliceHandle, "Watch Guru Support", "EVERYONE")
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));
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
        as(alice, get("/api/v1/me")).andExpect(status().isOk());

        // The handle is held for its former owner for 14 days, so nobody can
        // take it over to pass for them; it reads as taken.
        profile(carol, aliceHandle, "Carol", "EVERYONE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_TAKEN.wire()));
        jdbc.update("UPDATE social_handle_hold SET held_until = now() - INTERVAL '1 minute' WHERE handle = ?",
                aliceHandle);
        profile(carol, aliceHandle, "Carol", "EVERYONE").andExpect(status().isOk());
    }

    @Test
    @DisplayName("the guidelines link follows the app's language where a translation exists")
    void guidelinesInGerman() throws Exception {
        as(alice, get("/api/v1/social/me").header(HttpHeaders.ACCEPT_LANGUAGE, "de-CH"))
                .andExpect(jsonPath("$.guidelinesUrl").value("https://watchguru.moonwiselabs.com/community-guidelines.de"));
        as(alice, get("/api/v1/social/me").header(HttpHeaders.ACCEPT_LANGUAGE, "fr"))
                .andExpect(jsonPath("$.guidelinesUrl").value("https://watchguru.moonwiselabs.com/community-guidelines"));
        as(alice, get("/api/v1/social/me"))
                .andExpect(jsonPath("$.guidelinesUrl").value("https://watchguru.moonwiselabs.com/community-guidelines"));
    }

    @Test
    @DisplayName("a handle can be checked while typed, with the same answers saving would give")
    void checkingAHandle() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        as(bob, get("/api/v1/social/handles/" + aliceHandle.toUpperCase()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("TAKEN"));
        as(alice, get("/api/v1/social/handles/@" + aliceHandle))
                .andExpect(jsonPath("$.result").value("YOURS"));
        as(bob, get("/api/v1/social/handles/" + bobHandle)).andExpect(jsonPath("$.result").value("AVAILABLE"));
        as(bob, get("/api/v1/social/handles/ab")).andExpect(jsonPath("$.result").value("INVALID"));
        as(bob, get("/api/v1/social/handles/admin")).andExpect(jsonPath("$.result").value("NOT_ALLOWED"));

        // Held for its former owner: taken to anybody else.
        profile(alice, "alice9_" + seed, "Alice", "EVERYONE").andExpect(status().isOk());
        as(bob, get("/api/v1/social/handles/" + aliceHandle)).andExpect(jsonPath("$.result").value("TAKEN"));
        as(alice, get("/api/v1/social/handles/" + aliceHandle)).andExpect(jsonPath("$.result").value("AVAILABLE"));

        // A banned account hears what saving would tell it.
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        sanction(carolHandle, "banned_at");
        as(carol, get("/api/v1/social/handles/carol9_" + seed))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SocialException.BANNED.wire()));
    }

    @Test
    @DisplayName("a profile that asked to follow you says so, until you answer")
    void requestShownOnProfile() throws Exception {
        profile(alice, aliceHandle, "Alice", "APPROVED").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());

        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.requestedYou").value(true))
                .andExpect(jsonPath("$.followsYou").value(false));
        as(alice, post("/api/v1/social/requests/" + bobHandle + "/accept")).andExpect(status().is2xxSuccessful());
        as(alice, get("/api/v1/social/users/" + bobHandle))
                .andExpect(jsonPath("$.requestedYou").value(false))
                .andExpect(jsonPath("$.followsYou").value(true));
    }

    @Test
    @DisplayName("a handle given up is held for its former owner, who can take it back")
    void handleHold() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        String renamed = "alice2_" + seed;
        profile(alice, renamed, "Alice", "EVERYONE").andExpect(status().isOk());

        profile(bob, aliceHandle, "Bob", "EVERYONE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_TAKEN.wire()));
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
    }

    @Test
    @DisplayName("a ban survives deleting the account and signing in again with the same ID")
    void banOutlivesTheAccount() throws Exception {
        String subject = "test:ban-" + seed;
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        jdbc.update("UPDATE app_user SET auth_subject = ? WHERE id = (SELECT user_id FROM social_profile WHERE handle = ?)",
                subject, bobHandle);
        sanction(bobHandle, "banned_at");

        as(bob, delete("/api/v1/me")).andExpect(status().isNoContent());

        // Signed in again: a new account with the same sign-in.
        AppUser again = users.save(new AppUser("bob-again-" + seed + "@example.com", "Bob Legal-Name"));
        jdbc.update("UPDATE app_user SET auth_subject = ? WHERE id = ?", subject, again.getId());
        String bobAgain = "Bearer " + tokens.issue(again, Instant.now()).token();

        as(bobAgain, get("/api/v1/social/me"))
                .andExpect(jsonPath("$.profile").doesNotExist())
                .andExpect(jsonPath("$.banned").value(true));
        profile(bobAgain, "bob3_" + seed, "Bob", "EVERYONE")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SocialException.BANNED.wire()));
        // Only a hash of the sign-in is kept, never the sign-in itself.
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(subject.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_ban WHERE subject_hash = ?", Integer.class,
                hash)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_ban WHERE subject_hash = ?", Integer.class,
                subject)).isZero();

        // Somebody else is not caught by it.
        as(alice, get("/api/v1/social/me")).andExpect(jsonPath("$.banned").value(false));
    }

    @Test
    @DisplayName("a hidden (not banned) account that is deleted leaves nothing behind")
    void hideIsNotCarriedOver() throws Exception {
        String subject = "test:hide-" + seed;
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        jdbc.update("UPDATE app_user SET auth_subject = ? WHERE id = (SELECT user_id FROM social_profile WHERE handle = ?)",
                subject, bobHandle);
        sanction(bobHandle, "hidden_at");
        as(bob, delete("/api/v1/me")).andExpect(status().isNoContent());

        AppUser again = users.save(new AppUser("bob-hide-" + seed + "@example.com", "Bob Legal-Name"));
        jdbc.update("UPDATE app_user SET auth_subject = ? WHERE id = ?", subject, again.getId());
        String bobAgain = "Bearer " + tokens.issue(again, Instant.now()).token();
        as(bobAgain, get("/api/v1/social/me")).andExpect(jsonPath("$.banned").value(false));
        profile(bobAgain, "bob4_" + seed, "Bob", "EVERYONE").andExpect(status().isOk());
    }

    @Test
    @DisplayName("renaming again and again holds only the handle given up last")
    void oneHoldPerOwner() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(alice, "alice2_" + seed, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(alice, "alice3_" + seed, "Alice", "EVERYONE").andExpect(status().isOk());

        profile(bob, aliceHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, "alice2_" + seed, "Carol", "EVERYONE")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.HANDLE_TAKEN.wire()));
    }

    @Test
    @DisplayName("unfollowing does not hand back the daily follow cap")
    void followCapCountsUndoneFollows() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        jdbc.update("""
                        INSERT INTO follow_log (follower_id, created_at)
                        SELECT user_id, now() FROM social_profile, generate_series(1, ?) WHERE handle = ?""",
                SocialService.FOLLOWS_PER_DAY, aliceHandle);

        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(SocialException.TOO_MANY_FOLLOWS.wire()));

        // Entries older than a day no longer count.
        jdbc.update("UPDATE follow_log SET created_at = now() - INTERVAL '25 hours'");
        as(alice, put("/api/v1/social/users/" + bobHandle + "/follow")).andExpect(status().isOk());
        as(alice, delete("/api/v1/social/users/" + bobHandle + "/follow")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM follow_log l JOIN social_profile p ON p.user_id = l.follower_id
                        WHERE p.handle = ? AND l.created_at > now() - INTERVAL '1 hour'""",
                Integer.class, aliceHandle)).isEqualTo(1);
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

        // The start of any word in a name, in any alphabet and case.
        profile(carol, carolHandle, "Zoë Çelik " + seed, "EVERYONE").andExpect(status().isOk());
        as(alice, get("/api/v1/social/users").param("query", "çeli " + seed))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(carolHandle));
        as(alice, get("/api/v1/social/users").param("query", "ZOË " + seed.substring(0, 3)))
                .andExpect(jsonPath("$[0].handle").value(carolHandle));
        // Inside a word is not the start of one.
        as(alice, get("/api/v1/social/users").param("query", "elik " + seed))
                .andExpect(jsonPath("$", hasSize(0)));
        // Combining marks belong to the word: an Indic name, and an accent
        // typed as a separate mark.
        profile(bob, bobHandle, "\u092A\u094D\u0930\u093F\u092F\u093E Ame\u0301lie " + seed, "EVERYONE")
                .andExpect(status().isOk());
        as(alice, get("/api/v1/social/users").param("query", "\u092A\u094D\u0930\u093F " + seed))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(bobHandle));
        as(alice, get("/api/v1/social/users").param("query", "Am\u00E9l " + seed))
                .andExpect(jsonPath("$[0].handle").value(bobHandle));
        // Odd characters make neither a broken query nor a match-all.
        as(alice, get("/api/v1/social/users").param("query", "!& |:*"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("followers and following can be searched the way people search matches")
    void searchingConnections() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bobby Tables", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Zoë Çelik", "ONLY_ME").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        as(carol, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        String followers = "/api/v1/social/users/" + aliceHandle + "/followers";

        // No query, or a blank one: everybody, as before.
        as(alice, get(followers)).andExpect(jsonPath("$", hasSize(2)));
        as(alice, get(followers).param("q", "  ")).andExpect(jsonPath("$", hasSize(2)));
        // A word of the name, one letter is enough here; the owner sees an only-me follower too.
        as(alice, get(followers).param("q", "ç"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(carolHandle));
        as(alice, get(followers).param("q", "bob tab"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(bobHandle));
        // The start of the handle, with or without @.
        as(alice, get(followers).param("q", "@" + bobHandle.substring(0, 4).toUpperCase()))
                .andExpect(jsonPath("$[0].handle").value(bobHandle));
        // Nothing that could match, and odd characters: an empty list, not everybody.
        as(alice, get(followers).param("q", "!& |:*"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
        // Following works the same way.
        as(bob, get("/api/v1/social/users/" + bobHandle + "/following").param("q", "ali"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(aliceHandle));
        // Bob sees Alice's followers without Carol, who chose only me, query or not.
        as(bob, get(followers).param("q", "zo")).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("somebody blocked who has since left Friends stays on the blocked list and can be unblocked")
    void blockedWhoLeft() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, delete("/api/v1/social/me")).andExpect(status().isNoContent());

        as(alice, get("/api/v1/social/blocks"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(bobHandle))
                .andExpect(jsonPath("$[0].name").value("Bob"));

        // The handle passes to Carol, whom Alice blocks too: unblocking by
        // the handle lifts Carol's block only, and Bob's stays.
        jdbc.update("DELETE FROM social_handle_hold WHERE handle = ?", bobHandle);
        profile(carol, bobHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/blocks")).andExpect(jsonPath("$", hasSize(2)));
        as(alice, delete("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/blocks"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].name").value("Bob"));
        // Carol changes handle; now the old one names only Bob, who has left.
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(alice, delete("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/blocks")).andExpect(jsonPath("$", hasSize(0)));
    }

    // ---- watching (step 2) --------------------------------------------------

    private ResultActions sharing(String bearer, String handle, String name, boolean share) throws Exception {
        return mvc.perform(put("/api/v1/social/me")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"handle":"%s","name":"%s","visibility":"EVERYONE","shareWatching":%s,"acceptedGuidelinesVersion":2}"""
                        .formatted(handle, name, share)));
    }

    @Test
    @DisplayName("a feed entry can be liked by the people whose feed shows it, and by nobody else")
    void likes() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(10));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Arrival " + seed, "MOVIE", false);
        watched(aliceHandle, film, null, java.time.Duration.ofDays(1));

        String body = as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].likes").value(0))
                .andExpect(jsonPath("$.items[0].liked").value(false))
                .andReturn().getResponse().getContentAsString();
        long id = com.jayway.jsonpath.JsonPath.<Number>read(body, "$.items[0].id").longValue();
        String like = "/api/v1/social/viewings/" + id + "/like";

        as(bob, put(like)).andExpect(status().isOk())
                .andExpect(jsonPath("$.likes").value(1))
                .andExpect(jsonPath("$.liked").value(true));
        // Twice is still one like.
        as(bob, put(like)).andExpect(jsonPath("$.likes").value(1));
        as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items[0].likes").value(1))
                .andExpect(jsonPath("$.items[0].liked").value(true));
        // The owner sees the count on their own page, but cannot like it.
        as(alice, get("/api/v1/social/users/" + aliceHandle + "/watching"))
                .andExpect(jsonPath("$.items[0].likes").value(1))
                .andExpect(jsonPath("$.items[0].liked").value(false));
        as(alice, put(like)).andExpect(status().isNotFound());
        // Somebody who does not follow Alice, and a viewing that does not exist.
        as(carol, put(like)).andExpect(status().isNotFound());
        as(bob, put("/api/v1/social/viewings/" + (id + 1_000_000) + "/like")).andExpect(status().isNotFound());

        as(bob, delete(like)).andExpect(status().isOk())
                .andExpect(jsonPath("$.likes").value(0))
                .andExpect(jsonPath("$.liked").value(false));

        // A block takes the like away.
        as(bob, put(like)).andExpect(jsonPath("$.likes").value(1));
        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/users/" + aliceHandle + "/watching"))
                .andExpect(jsonPath("$.items[0].likes").value(0));
    }

    @Test
    @DisplayName("likes stay on a binge as it grows, and can be taken back from its newest episode")
    void likesOnABinge() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(60));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        as(carol, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long series = title("Dark " + seed, "TV_SERIES", false);
        watched(aliceHandle, series, episode(series, 1), java.time.Duration.ofHours(5));

        long first = feedId(bob);
        as(bob, put("/api/v1/social/viewings/" + first + "/like")).andExpect(jsonPath("$.likes").value(1));
        as(carol, put("/api/v1/social/viewings/" + first + "/like")).andExpect(jsonPath("$.likes").value(2));
        // Carol is hidden by a moderator: her like no longer counts.
        sanction(carolHandle, "hidden_at");
        // One more episode: the card's newest viewing changes, its likes do not.
        watched(aliceHandle, series, episode(series, 2), java.time.Duration.ofHours(4));
        long second = feedId(bob);
        org.assertj.core.api.Assertions.assertThat(second).isNotEqualTo(first);
        as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].episodeCount").value(2))
                .andExpect(jsonPath("$.items[0].likes").value(1))
                .andExpect(jsonPath("$.items[0].liked").value(true));
        // Taken back from the new card, it goes from the whole binge.
        as(bob, delete("/api/v1/social/viewings/" + second + "/like"))
                .andExpect(jsonPath("$.likes").value(0))
                .andExpect(jsonPath("$.liked").value(false));
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items[0].liked").value(false));

        // Liked, then unfollowed: it can still be taken back, and says nothing.
        as(bob, put("/api/v1/social/viewings/" + second + "/like")).andExpect(jsonPath("$.likes").value(1));
        as(bob, delete("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isNoContent());
        as(bob, put("/api/v1/social/viewings/" + second + "/like")).andExpect(status().isNotFound());
        as(bob, delete("/api/v1/social/viewings/" + second + "/like")).andExpect(status().isOk())
                .andExpect(jsonPath("$.likes").value(0));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM viewing_like WHERE watch_event_id = ?", Integer.class, second)).isZero();

        // Outside the feed's 30 days: not likeable.
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Old " + seed, "MOVIE", false);
        watched(aliceHandle, film, null, java.time.Duration.ofDays(40), "MANUAL", java.time.Duration.ofDays(40));
        long old = jdbc.queryForObject("SELECT max(id) FROM watch_event WHERE title_id = ?", Long.class, film);
        as(bob, put("/api/v1/social/viewings/" + old + "/like")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("the owner sees who liked their viewings, with a badge until they look; nobody else does")
    void likesForTheOwner() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(10));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        as(carol, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Arrival " + seed, "MOVIE", false);
        watched(aliceHandle, film, null, java.time.Duration.ofDays(1));
        as(alice, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenLikes").value(0));

        long id = feedId(bob);
        as(bob, put("/api/v1/social/viewings/" + id + "/like")).andExpect(status().isOk());
        as(carol, put("/api/v1/social/viewings/" + id + "/like")).andExpect(status().isOk());

        as(alice, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenLikes").value(2));
        String body = as(alice, get("/api/v1/social/likes")).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                // Newest first.
                .andExpect(jsonPath("$[0].person.handle").value(carolHandle))
                .andExpect(jsonPath("$[0].person.followsYou").value(true))
                .andExpect(jsonPath("$[0].viewingId").value(id))
                .andExpect(jsonPath("$[0].titleId").value(film))
                .andExpect(jsonPath("$[1].person.handle").value(bobHandle))
                .andReturn().getResponse().getContentAsString();
        String newest = com.jayway.jsonpath.JsonPath.read(body, "$[0].likedAt");
        as(alice, get("/api/v1/social/viewings/" + id + "/likers"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].handle").value(carolHandle));

        // Only the owner learns who: everybody else gets the one 404.
        as(bob, get("/api/v1/social/viewings/" + id + "/likers")).andExpect(status().isNotFound());
        as(bob, get("/api/v1/social/likes")).andExpect(jsonPath("$", hasSize(0)));

        // Seen up to the newest the app showed.
        // As an app sends it: cut to milliseconds, which still covers the like.
        String newestMillis = Instant.parse(newest).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
        as(alice, post("/api/v1/social/likes/seen").param("through", newestMillis)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenLikes").value(0));

        // A block either way, or a moderator hiding the liker, hides their like.
        as(carol, put("/api/v1/social/blocks/" + aliceHandle)).andExpect(status().isNoContent());
        as(alice, get("/api/v1/social/likes"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].person.handle").value(bobHandle));
        sanction(bobHandle, "hidden_at");
        as(alice, get("/api/v1/social/likes")).andExpect(jsonPath("$", hasSize(0)));
        as(alice, get("/api/v1/social/viewings/" + id + "/likers")).andExpect(jsonPath("$", hasSize(0)));
    }

    private long feedId(String bearer) throws Exception {
        String body = as(bearer, get("/api/v1/social/feed")).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.<Number>read(body, "$.items[0].id").longValue();
    }

    /** Moves the start of sharing back, as if it had been turned on {@code ago}. */
    private void sharingSince(String handle, java.time.Duration ago) {
        jdbc.update("UPDATE social_profile SET share_watching_since = ? WHERE handle = ?",
                java.sql.Timestamp.from(Instant.now().minus(ago)), handle);
    }

    private long title(String name, String type, boolean adult) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                        VALUES (?, ?, ?, ?) RETURNING id""",
                Long.class, TestIds.next(), type, name, adult);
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
        sharingSince(aliceHandle, java.time.Duration.ofMinutes(30));
        // Watched before sharing was turned on: still private.
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        // So is past history a first Trakt sync brings in now.
        watched(aliceHandle, film, null, java.time.Duration.ofDays(3), "STREAMING_SYNC", java.time.Duration.ZERO);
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
    @DisplayName("a title screen lists the people one follows who watched it, on the feed's terms, with no time limit")
    void titleWatchers() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(400));
        sharing(carol, carolHandle, "Carol", true).andExpect(status().isOk());
        sharingSince(carolHandle, java.time.Duration.ofDays(400));
        long series = title("Severance " + seed, "TV_SERIES", false);
        long one = episode(series, 1);
        long two = episode(series, 2);
        long three = episode(series, 3);
        long four = episode(series, 4);
        String path = "/api/v1/social/titles/" + series + "/watchers";

        // Not in Friends: an empty list, not an error.
        as(bob, get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.watchers", hasSize(0)));

        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        // Two months ago, outside the feed's window, twice the same episode: still one person, two episodes.
        watched(aliceHandle, series, one, java.time.Duration.ofDays(60), "MANUAL", java.time.Duration.ofDays(60));
        watched(aliceHandle, series, two, java.time.Duration.ofDays(59), "MANUAL", java.time.Duration.ofDays(59));
        watched(aliceHandle, series, two, java.time.Duration.ofDays(10), "MANUAL", java.time.Duration.ofDays(10));
        // None of these count: a file import, a date in the future, and a
        // catch-up mark (two episodes at one instant).
        watched(aliceHandle, series, three, java.time.Duration.ofDays(5), "FILE_IMPORT", java.time.Duration.ofDays(5));
        watched(aliceHandle, series, three, java.time.Duration.ofDays(-3), "MANUAL", java.time.Duration.ZERO);
        Instant catchUp = Instant.now().minus(java.time.Duration.ofDays(2));
        for (long episode : new long[]{three, four}) {
            jdbc.update("""
                            INSERT INTO watch_event (user_id, title_id, episode_id, watched_at, origin, created_at)
                            SELECT user_id, ?, ?, ?, 'MANUAL', now() FROM social_profile WHERE handle = ?""",
                    series, episode, java.sql.Timestamp.from(catchUp), aliceHandle);
        }
        // Carol watched it too, but Bob does not follow her.
        watched(carolHandle, series, one, java.time.Duration.ofDays(1));

        as(bob, get(path))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.watchers", hasSize(1)))
                .andExpect(jsonPath("$.watchers[0].handle").value(aliceHandle))
                .andExpect(jsonPath("$.watchers[0].name").value("Alice"))
                .andExpect(jsonPath("$.watchers[0].episodes").value(2));

        // A film counts no episodes.
        long film = title("Film " + seed, "MOVIE", false);
        watched(aliceHandle, film, null, java.time.Duration.ofDays(3));
        as(bob, get("/api/v1/social/titles/" + film + "/watchers"))
                .andExpect(jsonPath("$.watchers[0].episodes").value(0));

        // An adult title never names anyone.
        long adult = title("Adult " + seed, "MOVIE", true);
        watched(aliceHandle, adult, null, java.time.Duration.ofDays(3));
        as(bob, get("/api/v1/social/titles/" + adult + "/watchers")).andExpect(jsonPath("$.watchers", hasSize(0)));

        // Following Carol too: both, newest first.
        as(bob, put("/api/v1/social/users/" + carolHandle + "/follow")).andExpect(status().isOk());
        as(bob, get(path))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.watchers[0].handle").value(carolHandle))
                .andExpect(jsonPath("$.watchers[1].handle").value(aliceHandle));

        // A block, either way, removes the person.
        as(carol, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, get(path)).andExpect(jsonPath("$.watchers", hasSize(1)))
                .andExpect(jsonPath("$.watchers[0].handle").value(aliceHandle));

        // Sharing off: gone.
        sharing(alice, aliceHandle, "Alice", false).andExpect(status().isOk());
        as(bob, get(path)).andExpect(jsonPath("$.watchers", hasSize(0)));
    }

    @Test
    @DisplayName("the feed groups a run of episodes and leaves out imports, adult titles, old and future viewings")
    void whatTheFeedShows() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(60));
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
                        {"handle":"%s","name":"Alice","visibility":"APPROVED","shareWatching":true,"acceptedGuidelinesVersion":2}"""
                        .formatted(aliceHandle))).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(1));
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

    private static java.time.Duration minutes(long n) {
        return java.time.Duration.ofMinutes(n);
    }

    @Test
    @DisplayName("a binge is one row while each episode is within 12 hours of the last; catch-up marks are left out")
    void runsOfEpisodes() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(7));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());

        // Ten hours apart each, twenty from first to last: one run.
        long chained = title("Chained " + seed, "TV_SERIES", false);
        watched(aliceHandle, chained, episode(chained, 1), minutes(21 * 60));
        watched(aliceHandle, chained, episode(chained, 2), minutes(11 * 60));
        watched(aliceHandle, chained, episode(chained, 3), minutes(60));
        // Twelve hours and six minutes apart: two.
        long apart = title("Apart " + seed, "TV_SERIES", false);
        watched(aliceHandle, apart, episode(apart, 1), minutes(90 + 12 * 60 + 6));
        watched(aliceHandle, apart, episode(apart, 2), minutes(90));
        // Earlier episodes marked all at once on catching up: not a viewing.
        long caughtUp = title("Caught up " + seed, "TV_SERIES", false);
        long first = episode(caughtUp, 1);
        long second = episode(caughtUp, 2);
        watched(aliceHandle, caughtUp, second, minutes(120));
        jdbc.update("""
                INSERT INTO watch_event (user_id, title_id, episode_id, watched_at, origin, created_at)
                SELECT user_id, title_id, ?, watched_at, origin, created_at FROM watch_event WHERE episode_id = ?""",
                first, second);

        as(bob, get("/api/v1/social/feed"))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].title").value("Chained " + seed))
                .andExpect(jsonPath("$.items[0].episodeCount").value(3))
                .andExpect(jsonPath("$.items[1].title").value("Apart " + seed))
                .andExpect(jsonPath("$.items[1].episodeCount").value(1))
                .andExpect(jsonPath("$.items[2].title").value("Apart " + seed))
                .andExpect(jsonPath("$.items[2].episodeCount").value(1));
    }

    @Test
    @DisplayName("pages follow on without repeating a binge, and someone else in between does not split one")
    void paging() throws Exception {
        int batch = SocialService.FEED_BATCH;
        SocialService.FEED_BATCH = 3;
        try {
            sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
            sharingSince(aliceHandle, java.time.Duration.ofDays(7));
            sharing(carol, carolHandle, "Carol", true).andExpect(status().isOk());
            sharingSince(carolHandle, java.time.Duration.ofDays(7));
            profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
            as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
            as(bob, put("/api/v1/social/users/" + carolHandle + "/follow")).andExpect(status().isOk());

            long series = title("Series " + seed, "TV_SERIES", false);
            long other = title("Other " + seed, "TV_SERIES", false);
            watched(aliceHandle, series, episode(series, 1), minutes(40 * 60));
            watched(aliceHandle, other, episode(other, 1), minutes(30 * 60));
            watched(aliceHandle, other, episode(other, 2), minutes(20 * 60));
            watched(aliceHandle, series, episode(series, 2), minutes(10 * 60));
            watched(aliceHandle, series, episode(series, 3), minutes(9 * 60));
            watched(carolHandle, title("Carol's film " + seed, "MOVIE", false), null, minutes(8 * 60 + 30));
            watched(aliceHandle, series, episode(series, 4), minutes(8 * 60));
            watched(aliceHandle, series, episode(series, 5), minutes(7 * 60));
            watched(aliceHandle, series, episode(series, 6), minutes(6 * 60));

            // S6 S5 S4 | film S3 S2 | O2 O1 S1
            String first = as(bob, get("/api/v1/social/feed"))
                    .andExpect(jsonPath("$.items", hasSize(1)))
                    .andExpect(jsonPath("$.items[0].title").value("Series " + seed))
                    .andExpect(jsonPath("$.items[0].episodeCode").value("S01E06"))
                    .andExpect(jsonPath("$.next").exists())
                    .andReturn().getResponse().getContentAsString();
            String second = as(bob, get("/api/v1/social/feed").param("cursor", next(first)))
                    // The rest of the binge is not shown again.
                    .andExpect(jsonPath("$.items", hasSize(1)))
                    .andExpect(jsonPath("$.items[0].handle").value(carolHandle))
                    .andReturn().getResponse().getContentAsString();
            String third = as(bob, get("/api/v1/social/feed").param("cursor", next(second)))
                    .andExpect(jsonPath("$.items", hasSize(2)))
                    .andExpect(jsonPath("$.items[0].title").value("Other " + seed))
                    .andExpect(jsonPath("$.items[0].episodeCount").value(2))
                    .andExpect(jsonPath("$.items[1].title").value("Series " + seed))
                    .andExpect(jsonPath("$.items[1].episodeCode").value("S01E01"))
                    .andReturn().getResponse().getContentAsString();
            as(bob, get("/api/v1/social/feed").param("cursor", next(third)))
                    .andExpect(jsonPath("$.items", hasSize(0)))
                    .andExpect(jsonPath("$.next").doesNotExist());
        } finally {
            SocialService.FEED_BATCH = batch;
        }
    }

    private static String next(String page) {
        return com.jayway.jsonpath.JsonPath.read(page, "$.next");
    }

    @Test
    @DisplayName("the feed stops showing someone who is hidden, goes private, or is unfollowed")
    void feedFollowsTheRules() throws Exception {
        sharing(alice, aliceHandle, "Alice", true).andExpect(status().isOk());
        sharingSince(aliceHandle, java.time.Duration.ofDays(1));
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        watched(aliceHandle, title("Film " + seed, "MOVIE", false), null, minutes(60));
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(1)));

        sanction(aliceHandle, "hidden_at");
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        jdbc.update("DELETE FROM social_sanction WHERE user_id = (SELECT user_id FROM social_profile WHERE handle = ?)",
                aliceHandle);
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(1)));

        profile(alice, aliceHandle, "Alice", "ONLY_ME").andExpect(status().isOk());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
        // Her own list still shows it to her.
        as(alice, get("/api/v1/social/users/" + aliceHandle + "/watching")).andExpect(jsonPath("$.items", hasSize(1)));
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());

        as(bob, delete("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/feed")).andExpect(jsonPath("$.items", hasSize(0)));
    }

    private ResultActions recommend(String bearer, long titleId, String note, String... to) throws Exception {
        String handles = java.util.Arrays.stream(to).map(h -> "\"" + h + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        return mvc.perform(post("/api/v1/social/recommendations")
                .header(HttpHeaders.AUTHORIZATION, bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"to\":[" + handles + "],\"titleId\":" + titleId
                        + (note == null ? "" : ",\"note\":\"" + note + "\"") + "}"));
    }

    @Test
    @DisplayName("a recommendation goes only to someone who follows the sender, and lands in their list")
    void recommendToFollowers() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        profile(carol, carolHandle, "Carol", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Paddington 2 " + seed, "MOVIE", false);

        // Carol does not follow Alice: to her alone, the one 404.
        recommend(alice, film, "You will love it", carolHandle)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("user_not_found"));
        // Nor the other way round: Alice does not follow Bob.
        recommend(bob, film, null, aliceHandle).andExpect(status().isNotFound());

        // With Bob as well, Carol is skipped and Bob gets it.
        recommend(alice, film, "  You will\\nlove it  ", bobHandle, carolHandle).andExpect(status().isNoContent());
        as(carol, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(0)));
        // Twice is once.
        recommend(alice, film, null, bobHandle).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenRecommendations").value(1));
        String list = as(bob, get("/api/v1/social/recommendations"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].handle").value(aliceHandle))
                .andExpect(jsonPath("$[0].name").value("Alice"))
                .andExpect(jsonPath("$[0].title").value("Paddington 2 " + seed))
                .andExpect(jsonPath("$[0].note").value("You will love it"))
                .andExpect(jsonPath("$[0].seen").value(false))
                .andExpect(jsonPath("$[0].inLibrary").value(false))
                .andExpect(jsonPath("$[0].providerId").isNumber())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(list, "$[0].id")).longValue();
        // Once Bob has it in his library, with any status, the list says so.
        jdbc.update("INSERT INTO watchlist_item (user_id, title_id, status) "
                + "SELECT user_id, ?, 'WATCHLIST' FROM social_profile WHERE handle = ?", film, bobHandle);
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$[0].inLibrary").value(true));
        // One that arrives after the list was read keeps its badge.
        recommend(alice, title("Later " + seed, "MOVIE", false), null, bobHandle).andExpect(status().isNoContent());
        as(bob, post("/api/v1/social/recommendations/seen").param("through", Long.toString(id)))
                .andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenRecommendations").value(1));
        as(bob, post("/api/v1/social/recommendations/seen")).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenRecommendations").value(0));

        // Only the recipient can dismiss it.
        as(alice, delete("/api/v1/social/recommendations/" + id)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(2)));
        as(bob, delete("/api/v1/social/recommendations/" + id)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(1)));
        // Dismissed stays dismissed: sending it again does nothing.
        recommend(alice, film, null, bobHandle).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    @DisplayName("notes are filtered and short, adult titles cannot be recommended, and a day has a cap")
    void whatCanBeRecommended() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Film " + seed, "MOVIE", false);

        recommend(alice, film, "x".repeat(201), bobHandle)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("note_invalid"));
        recommend(alice, title("Adult " + seed, "MOVIE", true), null, bobHandle)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("title_not_found"));
        recommend(alice, film, null, aliceHandle).andExpect(status().isNotFound());
        recommend(alice, film, "see https://example.test", bobHandle)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("content_not_allowed"));
        recommend(alice, film, "cheap at www.example.test", bobHandle)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("content_not_allowed"));

        for (int i = 0; i < SocialService.RECOMMENDATIONS_PER_DAY; i++) {
            recommend(alice, title("Film " + i + " " + seed, "MOVIE", false), null, bobHandle)
                    .andExpect(status().isNoContent());
        }
        recommend(alice, film, null, bobHandle)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("too_many_recommendations"));
    }

    @Test
    @DisplayName("a block, leaving Friends or a moderator's hiding takes recommendations away")
    void recommendationsFollowTheRules() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Film " + seed, "MOVIE", false);
        recommend(alice, film, null, bobHandle).andExpect(status().isNoContent());

        sanction(aliceHandle, "hidden_at");
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(0)));
        as(bob, get("/api/v1/social/me")).andExpect(jsonPath("$.profile.unseenRecommendations").value(0));
        // A hidden sender cannot send.
        recommend(alice, title("Other " + seed, "MOVIE", false), null, bobHandle).andExpect(status().isForbidden());
        jdbc.update("DELETE FROM social_sanction WHERE user_id = (SELECT user_id FROM social_profile WHERE handle = ?)",
                aliceHandle);
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(1)));

        as(bob, put("/api/v1/social/blocks/" + aliceHandle)).andExpect(status().isNoContent());
        as(bob, delete("/api/v1/social/blocks/" + aliceHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(0)));

        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        recommend(alice, film, null, bobHandle).andExpect(status().isNoContent());
        as(alice, delete("/api/v1/social/me")).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("reporting a recommendation keeps what it said for the moderators and removes it")
    void reportARecommendation() throws Exception {
        profile(alice, aliceHandle, "Alice", "EVERYONE").andExpect(status().isOk());
        profile(bob, bobHandle, "Bob", "EVERYONE").andExpect(status().isOk());
        as(bob, put("/api/v1/social/users/" + aliceHandle + "/follow")).andExpect(status().isOk());
        long film = title("Film " + seed, "MOVIE", false);
        recommend(alice, film, "buy cheap watches", bobHandle).andExpect(status().isNoContent());
        recommend(alice, title("Second " + seed, "MOVIE", false), "and cheap shoes", bobHandle)
                .andExpect(status().isNoContent());
        String list = as(bob, get("/api/v1/social/recommendations")).andReturn().getResponse().getContentAsString();
        long id = ((Number) com.jayway.jsonpath.JsonPath.read(list, "$[1].id")).longValue();
        long second = ((Number) com.jayway.jsonpath.JsonPath.read(list, "$[0].id")).longValue();

        // Someone else's recommendation is not theirs to report.
        mvc.perform(post("/api/v1/social/recommendations/" + id + "/report")
                        .header(HttpHeaders.AUTHORIZATION, carol)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/social/recommendations/" + id + "/report")
                        .header(HttpHeaders.AUTHORIZATION, bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isNoContent());
        // A second one from the same sender is kept too, while the first is still open.
        mvc.perform(post("/api/v1/social/recommendations/" + second + "/report")
                        .header(HttpHeaders.AUTHORIZATION, bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/recommendations")).andExpect(jsonPath("$", hasSize(0)));
        // The profile can still be reported separately.
        mvc.perform(post("/api/v1/social/users/" + aliceHandle + "/report")
                        .header(HttpHeaders.AUTHORIZATION, bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"SPAM\"}"))
                .andExpect(status().isNoContent());
        java.util.List<java.util.Map<String, Object>> reports = jdbc.queryForList(
                "SELECT subject, content FROM user_report WHERE reported_handle = ? ORDER BY id", aliceHandle);
        org.assertj.core.api.Assertions.assertThat(reports).hasSize(3);
        org.assertj.core.api.Assertions.assertThat(reports.get(0).get("subject")).isEqualTo("RECOMMENDATION");
        org.assertj.core.api.Assertions.assertThat((String) reports.get(0).get("content"))
                .isEqualTo("title " + film + " (Film " + seed + "): buy cheap watches");
        org.assertj.core.api.Assertions.assertThat((String) reports.get(1).get("content")).endsWith(": and cheap shoes");
        org.assertj.core.api.Assertions.assertThat(reports.get(2).get("subject")).isEqualTo("PROFILE");
    }
}
