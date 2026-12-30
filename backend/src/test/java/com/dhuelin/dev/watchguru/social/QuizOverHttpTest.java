package com.dhuelin.dev.watchguru.social;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.PostgresTestConfig;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import com.dhuelin.dev.watchguru.tracking.repository.AppUserRepository;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Quizzes (#90, step 4), end to end against Postgres: the shipped ones for
 * everybody, the ones people write only between people who may reach each
 * other, and the answers kept on the server until an attempt.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class QuizOverHttpTest {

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
    private String seed;

    @BeforeEach
    void setUp() {
        seed = Long.toString(System.nanoTime() % 100_000_000L, 36);
        alice = bearer("alice");
        bob = bearer("bob");
        carol = bearer("carol");
        aliceHandle = "alice_" + seed;
        bobHandle = "bob_" + seed;
    }

    private String bearer(String who) {
        AppUser user = users.save(new AppUser(who + "-" + seed + "@example.com", who));
        return "Bearer " + tokens.issue(user, Instant.now()).token();
    }

    private ResultActions as(String bearer, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, bearer));
    }

    private ResultActions json(String bearer, MockHttpServletRequestBuilder request, String body) throws Exception {
        return as(bearer, request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void profile(String bearer, String handle) throws Exception {
        json(bearer, put("/api/v1/social/me"), """
                {"handle":"%s","name":"%s","visibility":"EVERYONE","acceptedGuidelinesVersion":2}"""
                .formatted(handle, handle)).andExpect(status().isOk());
    }

    private long title(String name, boolean adult) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                        VALUES (?, 'MOVIE', ?, ?) RETURNING id""",
                Long.class, TestIds.next(), name, adult);
    }

    private static final String THREE = """
            [{"text":"Who directed it?","options":["Michael Mann","Ridley Scott"],"correct":0},
             {"text":"Which city?","options":["Los Angeles","Chicago","Miami"],"correct":0},
             {"text":"Who plays McCauley?","options":["Al Pacino","Robert De Niro"],"correct":1}]""";

    private ResultActions create(String bearer, long titleId, String questions) throws Exception {
        return json(bearer, post("/api/v1/social/quizzes"),
                "{\"titleId\":" + titleId + ",\"questions\":" + questions + "}");
    }

    private long created(String bearer, long titleId) throws Exception {
        String body = create(bearer, titleId, THREE).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.quiz.id")).longValue();
    }

    private ResultActions answer(String bearer, long quizId, String answers) throws Exception {
        return json(bearer, post("/api/v1/social/quizzes/" + quizId + "/attempts"), "{\"answers\":" + answers + "}");
    }

    private long official(String key) {
        return jdbc.queryForObject("SELECT id FROM quiz WHERE official_key = ?", Long.class, key);
    }

    @Test
    @DisplayName("the shipped quizzes are there for anybody signed in, without the answers")
    void officialQuizzes() throws Exception {
        long id = official("breaking-bad");
        as(carol, get("/api/v1/social/quizzes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].official").value(true))
                .andExpect(jsonPath("$[0].authorHandle").doesNotExist());
        String quiz = as(carol, get("/api/v1/social/quizzes/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quiz.title").value("Breaking Bad"))
                .andExpect(jsonPath("$.quiz.titleType").value("TV_SERIES"))
                .andExpect(jsonPath("$.quiz.tmdbId").value(1396))
                .andExpect(jsonPath("$.quiz.official").value(true))
                .andExpect(jsonPath("$.quiz.mine").value(false))
                .andExpect(jsonPath("$.quiz.yourScore").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(quiz).doesNotContain("correct").doesNotContain("answer");
        int questions = ((List<?>) JsonPath.read(quiz, "$.questions")).size();
        assertThat(questions).isBetween(QuizService.QUESTIONS_MIN, QuizService.QUESTIONS_MAX);
    }

    @Test
    @DisplayName("the first attempt is the one kept; another is scored and shown, and changes nothing")
    void attempts() throws Exception {
        long id = official("the-matrix");
        List<Integer> right = jdbc.queryForList(
                "SELECT correct FROM quiz_question WHERE quiz_id = ? ORDER BY position", Integer.class, id);
        int takers = jdbc.queryForObject("SELECT count(*) FROM quiz_attempt WHERE quiz_id = ?", Integer.class, id);

        answer(carol, id, "[0]").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));

        // All wrong but the first, and one left out.
        StringBuilder some = new StringBuilder("[" + right.get(0));
        for (int i = 1; i < right.size() - 1; i++) {
            some.append(",").append(right.get(i) == 0 ? 1 : 0);
        }
        some.append(",null]");
        answer(carol, id, some.toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(1))
                .andExpect(jsonPath("$.total").value(right.size()))
                .andExpect(jsonPath("$.correct", hasSize(right.size())))
                .andExpect(jsonPath("$.correct[1]").value(right.get(1)))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.firstScore").value(1));

        answer(carol, id, right.toString().replace(" ", ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.score").value(right.size()))
                .andExpect(jsonPath("$.first").value(false))
                .andExpect(jsonPath("$.firstScore").value(1));

        as(carol, get("/api/v1/social/quizzes/" + id))
                .andExpect(jsonPath("$.quiz.yourScore").value(1))
                .andExpect(jsonPath("$.quiz.yourTotal").value(right.size()))
                .andExpect(jsonPath("$.quiz.takers").value(takers + 1));
    }

    @Test
    @DisplayName("writing a quiz takes a profile, a title fit for everybody, and questions that pass the checks")
    void writing() throws Exception {
        long film = title("Heat " + seed, false);
        create(alice, film, THREE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.PROFILE_REQUIRED.wire()));
        profile(alice, aliceHandle);

        create(alice, title("Adult " + seed, true), THREE).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(SocialException.TITLE_NOT_FOUND.wire()));
        create(alice, film, """
                [{"text":"Who directed it?","options":["Michael Mann","Ridley Scott"],"correct":0}]""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));
        create(alice, film, THREE.replace("\"Chicago\"", "\"los angeles\"")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));
        create(alice, film, THREE.replace("\"correct\":1", "\"correct\":2")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));
        create(alice, film, THREE.replace("\"Chicago\"", "\"" + "x".repeat(81) + "\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));
        create(alice, film, THREE.replace("Which city?", "Which fucking city?")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));
        create(alice, film, THREE.replace("\"Chicago\"", "\"cheap-pills.com\"")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.NOT_ALLOWED.wire()));

        create(alice, film, THREE.replace("Which city?", "  Which\\n city? "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.quiz.titleId").value(film))
                .andExpect(jsonPath("$.quiz.title").value("Heat " + seed))
                .andExpect(jsonPath("$.quiz.official").value(false))
                .andExpect(jsonPath("$.quiz.authorHandle").value(aliceHandle))
                .andExpect(jsonPath("$.quiz.mine").value(true))
                .andExpect(jsonPath("$.questions", hasSize(3)))
                .andExpect(jsonPath("$.questions[1].text").value("Which city?"));

        as(alice, get("/api/v1/social/quizzes").param("titleId", Long.toString(film)))
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    @DisplayName("ten quizzes a day at most")
    void dailyCap() throws Exception {
        profile(alice, aliceHandle);
        long film = title("Heat " + seed, false);
        for (int i = 0; i < QuizService.QUIZZES_PER_DAY; i++) {
            created(alice, film);
        }
        create(alice, film, THREE).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(SocialException.TOO_MANY_QUIZZES.wire()));
    }

    @Test
    @DisplayName("people's quizzes reach only those who may reach others, and follow hiding and blocks")
    void whoSeesWhat() throws Exception {
        profile(alice, aliceHandle);
        profile(bob, bobHandle);
        long film = title("Heat " + seed, false);
        long id = created(alice, film);

        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.quiz.mine").value(false));
        // The author's own go is scored but not counted among the players.
        answer(alice, id, "[0,0,1]").andExpect(jsonPath("$.score").value(3));
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(jsonPath("$.quiz.takers").value(0))
                .andExpect(jsonPath("$.quiz.averagePercent").doesNotExist());
        // Without a profile, only the shipped ones.
        as(carol, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_NOT_FOUND.wire()));
        as(carol, get("/api/v1/social/quizzes").param("titleId", Long.toString(film)))
                .andExpect(jsonPath("$", hasSize(0)));

        // A block hides it both ways.
        as(bob, put("/api/v1/social/blocks/" + aliceHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
        as(bob, delete("/api/v1/social/blocks/" + aliceHandle)).andExpect(status().isNoContent());
        as(alice, put("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
        answer(bob, id, "[0,0,1]").andExpect(status().isNotFound());
        as(alice, delete("/api/v1/social/blocks/" + bobHandle)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());

        // A hidden author's go for everybody but the author.
        jdbc.update("INSERT INTO social_sanction (user_id, hidden_at, created_at) "
                + "SELECT user_id, now(), now() FROM social_profile WHERE handle = ?", aliceHandle);
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
        as(alice, get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());
        jdbc.update("DELETE FROM social_sanction WHERE user_id = (SELECT user_id FROM social_profile WHERE handle = ?)",
                aliceHandle);

        // An author who goes "only me" takes their quizzes with them, and cannot write more.
        json(alice, put("/api/v1/social/me"), """
                {"handle":"%s","name":"%s","visibility":"ONLY_ME","acceptedGuidelinesVersion":2}"""
                .formatted(aliceHandle, aliceHandle)).andExpect(status().isOk());
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
        as(alice, get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());
        create(alice, film, THREE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.PROFILE_PRIVATE.wire()));
        json(alice, put("/api/v1/social/me"), """
                {"handle":"%s","name":"%s","visibility":"EVERYONE","acceptedGuidelinesVersion":2}"""
                .formatted(aliceHandle, aliceHandle)).andExpect(status().isOk());
        as(bob, get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());

        // A moderator's take-down hides it from everybody.
        jdbc.update("UPDATE quiz SET removed_at = now() WHERE id = ?", id);
        as(alice, get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("only the author deletes a quiz, and leaving Friends deletes them all")
    void deleting() throws Exception {
        profile(alice, aliceHandle);
        profile(bob, bobHandle);
        long film = title("Heat " + seed, false);
        long first = created(alice, film);
        long second = created(alice, film);
        answer(bob, first, "[0,0,1]").andExpect(status().isOk());

        as(bob, delete("/api/v1/social/quizzes/" + first)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/quizzes/" + first)).andExpect(status().isOk());
        as(alice, delete("/api/v1/social/quizzes/" + first)).andExpect(status().isNoContent());
        as(bob, get("/api/v1/social/quizzes/" + first)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM quiz_attempt WHERE quiz_id = ?", Integer.class, first))
                .isZero();

        as(alice, delete("/api/v1/social/me")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM quiz WHERE id = ?", Integer.class, second)).isZero();
    }

    @Test
    @DisplayName("a quiz somebody wrote can be reported, keeping what it said; the shipped ones and one's own cannot")
    void reporting() throws Exception {
        profile(alice, aliceHandle);
        profile(bob, bobHandle);
        long film = title("Heat " + seed, false);
        long id = created(alice, film);

        json(bob, post("/api/v1/social/quizzes/" + official("titanic") + "/report"), "{\"reason\":\"SPAM\"}")
                .andExpect(status().isNotFound());
        json(alice, post("/api/v1/social/quizzes/" + id + "/report"), "{\"reason\":\"SPAM\"}")
                .andExpect(status().isNotFound());
        json(carol, post("/api/v1/social/quizzes/" + id + "/report"), "{\"reason\":\"SPAM\"}")
                .andExpect(status().isConflict());
        json(bob, post("/api/v1/social/quizzes/" + id + "/report"), "{\"reason\":\"ABUSE\",\"note\":\" mean \"}")
                .andExpect(status().isNoContent());
        // Again while the first is open: accepted, and nothing more filed.
        json(bob, post("/api/v1/social/quizzes/" + id + "/report"), "{\"reason\":\"SPAM\"}")
                .andExpect(status().isNoContent());

        List<Map<String, Object>> reports = jdbc.queryForList(
                "SELECT subject, content, note FROM user_report WHERE reported_handle = ?", aliceHandle);
        assertThat(reports).hasSize(1);
        assertThat(reports.get(0).get("subject")).isEqualTo("QUIZ");
        assertThat(reports.get(0).get("note")).isEqualTo("mean");
        assertThat((String) reports.get(0).get("content"))
                .startsWith("quiz " + id + " on Heat " + seed + ":")
                .contains("\nWho plays McCauley? [Al Pacino | Robert De Niro]");
    }
}
