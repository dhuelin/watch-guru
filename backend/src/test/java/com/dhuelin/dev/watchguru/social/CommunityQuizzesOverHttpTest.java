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
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Community quizzes (#151) end to end against Postgres: difficulty and
 * spoiler scope, players' ratings, flags that hide a question or a quiz, and
 * the author's edit that brings a question back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class CommunityQuizzesOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private JdbcTemplate jdbc;

    private String seed;
    private String author;
    private String authorHandle;
    /** Players with a Friends profile. */
    private final List<String> players = new ArrayList<>();

    private static final String THREE = """
            [{"text":"Who directed it?","options":["Michael Mann","Ridley Scott"],"correct":0},
             {"text":"Which city?","options":["Los Angeles","Chicago","Miami"],"correct":0},
             {"text":"Who plays McCauley?","options":["Al Pacino","Robert De Niro"],"correct":1}]""";
    private static final String FOUR = """
            [{"text":"Who directed it?","options":["Michael Mann","Ridley Scott"],"correct":0},
             {"text":"Which city?","options":["Los Angeles","Chicago","Miami"],"correct":0},
             {"text":"Who plays McCauley?","options":["Al Pacino","Robert De Niro"],"correct":1},
             {"text":"What year?","options":["1995","1999"],"correct":0}]""";

    @BeforeEach
    void setUp() throws Exception {
        seed = Long.toString(System.nanoTime() % 100_000_000L, 36);
        author = bearer("author");
        authorHandle = "au_" + seed;
        profile(author, authorHandle);
        players.clear();
        for (int i = 0; i < 6; i++) {
            String player = bearer("p" + i);
            profile(player, "p" + i + "_" + seed);
            players.add(player);
        }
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

    private long title(String type) {
        return jdbc.queryForObject("""
                        INSERT INTO title (tmdb_id, title_type, primary_title, adult)
                        VALUES (?, ?, ?, false) RETURNING id""",
                Long.class, TestIds.next(), type, "T " + seed);
    }

    private long quiz(long titleId, String extra) throws Exception {
        String body = json(author, post("/api/v1/social/quizzes"),
                "{\"titleId\":" + titleId + ",\"questions\":" + FOUR + extra + "}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.quiz.id")).longValue();
    }

    private void take(String bearer, long id, String answers) throws Exception {
        json(bearer, post("/api/v1/social/quizzes/" + id + "/attempts"), "{\"answers\":" + answers + "}")
                .andExpect(status().isOk());
    }

    private ResultActions rate(String bearer, long id, String body) throws Exception {
        return json(bearer, put("/api/v1/social/quizzes/" + id + "/rating"), body);
    }

    private ResultActions flag(String bearer, long id, String body) throws Exception {
        return json(bearer, post("/api/v1/social/quizzes/" + id + "/flags"), body);
    }

    private long questionId(long quiz, int position) {
        return jdbc.queryForObject("SELECT id FROM quiz_question WHERE quiz_id = ? AND position = ?", Long.class,
                quiz, position);
    }

    @Test
    @DisplayName("the author sets difficulty and, for a series only, how many seasons the quiz covers")
    void difficultyAndSeasons() throws Exception {
        long film = title("MOVIE");
        long series = title("TV_SERIES");
        json(author, post("/api/v1/social/quizzes"),
                "{\"titleId\":" + film + ",\"questions\":" + THREE + ",\"upToSeason\":2}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_INVALID.wire()));
        json(author, post("/api/v1/social/quizzes"),
                "{\"titleId\":" + series + ",\"questions\":" + THREE + ",\"upToSeason\":0}")
                .andExpect(status().isBadRequest());

        long plain = quiz(film, "");
        as(players.get(0), get("/api/v1/social/quizzes/" + plain))
                .andExpect(jsonPath("$.quiz.difficulty").value("MEDIUM"))
                .andExpect(jsonPath("$.quiz.upToSeason").doesNotExist())
                .andExpect(jsonPath("$.quiz.ratingCount").value(0))
                .andExpect(jsonPath("$.quiz.spoilerRisk").value(false))
                .andExpect(jsonPath("$.questions[0].id").isNumber())
                .andExpect(jsonPath("$.questions[0].correct").doesNotExist());

        long hard = quiz(series, ",\"difficulty\":\"HARD\",\"upToSeason\":2");
        as(players.get(0), get("/api/v1/social/quizzes/" + hard))
                .andExpect(jsonPath("$.quiz.difficulty").value("HARD"))
                .andExpect(jsonPath("$.quiz.upToSeason").value(2));
        // The author gets the answers, to edit.
        as(author, get("/api/v1/social/quizzes/" + hard))
                .andExpect(jsonPath("$.questions[2].correct").value(1));

        as(players.get(0), get("/api/v1/social/quizzes").param("titleId", Long.toString(series))
                .param("difficulty", "HARD")).andExpect(jsonPath("$", hasSize(1)));
        as(players.get(0), get("/api/v1/social/quizzes").param("titleId", Long.toString(series))
                .param("difficulty", "EASY")).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("a film quiz warns a player who tracks the film and hasn't finished it")
    void spoilerRisk() throws Exception {
        long film = title("MOVIE");
        long id = quiz(film, "");
        long player = jdbc.queryForObject("SELECT user_id FROM social_profile WHERE handle = ?", Long.class,
                "p0_" + seed);
        jdbc.update("INSERT INTO watchlist_item (user_id, title_id, status) VALUES (?, ?, 'WATCHLIST')", player, film);
        as(players.get(0), get("/api/v1/social/quizzes/" + id)).andExpect(jsonPath("$.quiz.spoilerRisk").value(true));
        jdbc.update("UPDATE watchlist_item SET status = 'COMPLETED' WHERE user_id = ? AND title_id = ?", player, film);
        as(players.get(0), get("/api/v1/social/quizzes/" + id)).andExpect(jsonPath("$.quiz.spoilerRisk").value(false));
    }

    @Test
    @DisplayName("players who took a quiz rate it; enough of them set the players' difficulty; worst sinks")
    void ratings() throws Exception {
        long film = title("MOVIE");
        long good = quiz(film, "");
        long bad = quiz(film, "");

        rate(players.get(0), good, "{\"stars\":5}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_NOT_TAKEN.wire()));
        rate(author, good, "{\"stars\":5}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_OWN.wire()));

        for (int i = 0; i < 3; i++) {
            take(players.get(i), good, "[0,0,1,0]");
            take(players.get(i), bad, "[0,0,1,0]");
        }
        rate(players.get(0), good, "{\"stars\":6}").andExpect(status().isBadRequest());
        rate(players.get(0), good, "{}").andExpect(status().isBadRequest());
        rate(players.get(0), good, "{\"stars\":5,\"difficulty\":\"HARD\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.yourStars").value(5))
                .andExpect(jsonPath("$.yourDifficulty").value("HARD"))
                .andExpect(jsonPath("$.playerDifficulty").doesNotExist());
        rate(players.get(1), good, "{\"stars\":4,\"difficulty\":\"HARD\"}").andExpect(status().isOk());
        // Only a difficulty: stars stay as they were for this player (none).
        rate(players.get(2), good, "{\"difficulty\":\"EASY\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.ratingCount").value(2))
                .andExpect(jsonPath("$.averageStars").value(4.5))
                .andExpect(jsonPath("$.playerDifficulty").value("HARD"));
        rate(players.get(2), good, "{\"stars\":3}").andExpect(jsonPath("$.yourDifficulty").value("EASY"))
                .andExpect(jsonPath("$.averageStars").value(4.0));

        for (int i = 0; i < 3; i++) {
            rate(players.get(i), bad, "{\"stars\":2}").andExpect(status().isOk());
        }
        String list = as(players.get(3), get("/api/v1/social/quizzes").param("titleId", Long.toString(film)))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Integer>>read(list, "$[*].id"))
                .containsExactly((int) good, (int) bad);
        String newest = as(players.get(3), get("/api/v1/social/quizzes").param("titleId", Long.toString(film))
                .param("sort", "NEW")).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<Integer>>read(newest, "$[*].id"))
                .containsExactly((int) bad, (int) good);
    }

    @Test
    @DisplayName("a quiz is in the language of its author's app, and a list starts with the player's own (#551)")
    void ownLanguageFirst() throws Exception {
        long film = title("MOVIE");
        long german = quizIn("de-CH", film);
        long english = quizIn("en", film);
        long french = quizIn("fr", film);
        assertThat(jdbc.queryForObject("SELECT language FROM quiz WHERE id = ?", String.class, german))
                .isEqualTo("de");
        // Loved by its one player, and still not what a German reads first.
        json(players.get(0), post("/api/v1/social/quizzes/" + french + "/attempts"), "{\"answers\":[0,0,0]}")
                .andExpect(status().isOk());
        rate(players.get(0), french, "{\"stars\":5}").andExpect(status().isOk());

        assertThat(listedIn("de", film, "TOP")).containsExactly(german, english, french);
        assertThat(listedIn("de", film, "NEW")).containsExactly(german, english, french);
        assertThat(listedIn("fr", film, "NEW")).containsExactly(french, english, german);
        // No quiz in Spanish: English, then the best rated of the others.
        assertThat(listedIn("es", film, "TOP")).containsExactly(english, french, german);
        assertThat(listedIn("en", film, "POPULAR")).containsExactly(english, french, german);
        // An app that does not say gets English.
        assertThat(listedIn(null, film, "TOP")).containsExactly(english, french, german);
    }

    private long quizIn(String language, long titleId) throws Exception {
        String body = json(author, post("/api/v1/social/quizzes").header(HttpHeaders.ACCEPT_LANGUAGE, language),
                "{\"titleId\":" + titleId + ",\"questions\":" + THREE + "}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.quiz.id")).longValue();
    }

    private List<Long> listedIn(String language, long titleId, String sort) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/v1/social/quizzes")
                .param("titleId", Long.toString(titleId)).param("sort", sort);
        if (language != null) {
            request.header(HttpHeaders.ACCEPT_LANGUAGE, language);
        }
        String body = as(players.get(3), request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.<List<Number>>read(body, "$[*].id").stream().map(Number::longValue).toList();
    }

    @Test
    @DisplayName("three players' flags hide a question; the author sees why, and an edit brings it back")
    void questionFlags() throws Exception {
        long film = title("MOVIE");
        long id = quiz(film, "");
        long second = questionId(id, 1);

        flag(players.get(0), id, "{\"questionId\":" + second + ",\"reason\":\"WRONG_ANSWER\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_NOT_TAKEN.wire()));
        for (int i = 0; i < 3; i++) {
            take(players.get(i), id, "[0,0,1,0]");
        }
        flag(players.get(0), id, "{\"questionId\":" + second + ",\"reason\":\"SPAM\"}")
                .andExpect(status().isBadRequest());
        flag(players.get(0), id, "{\"questionId\":" + second + ",\"reason\":\"WRONG_ANSWER\",\"note\":\"It's Chicago\"}")
                .andExpect(status().isNoContent());
        // Again by the same player: nothing new.
        flag(players.get(0), id, "{\"questionId\":" + second + ",\"reason\":\"UNCLEAR\"}")
                .andExpect(status().isNoContent());
        flag(players.get(1), id, "{\"questionId\":" + second + ",\"reason\":\"WRONG_ANSWER\"}")
                .andExpect(status().isNoContent());
        as(players.get(3), get("/api/v1/social/quizzes/" + id)).andExpect(jsonPath("$.questions", hasSize(4)));
        flag(players.get(2), id, "{\"questionId\":" + second + ",\"reason\":\"WRONG_ANSWER\"}")
                .andExpect(status().isNoContent());

        as(players.get(3), get("/api/v1/social/quizzes/" + id))
                .andExpect(jsonPath("$.questions", hasSize(3)))
                .andExpect(jsonPath("$.quiz.questionCount").value(3))
                .andExpect(jsonPath("$.questions[1].text").value("Who plays McCauley?"));
        take(players.get(3), id, "[0,1,0]");
        as(author, get("/api/v1/social/quizzes/" + id))
                .andExpect(jsonPath("$.questions", hasSize(4)))
                .andExpect(jsonPath("$.questions[1].hidden").value(true))
                .andExpect(jsonPath("$.questions[1].flagCount").value(3))
                .andExpect(jsonPath("$.questions[1].flagReason").value("WRONG_ANSWER"))
                .andExpect(jsonPath("$.questions[0].flagCount").value(0));

        // The author fixes it: it shows again; the others keep their ids.
        json(author, put("/api/v1/social/quizzes/" + id), "{\"questions\":"
                + FOUR.replace("\"Los Angeles\",\"Chicago\",\"Miami\"],\"correct\":0",
                "\"Los Angeles\",\"Chicago\",\"Miami\"],\"correct\":1") + "}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[1].hidden").value(false))
                .andExpect(jsonPath("$.questions[1].flagCount").value(0))
                .andExpect(jsonPath("$.quiz.updatedAt").isNotEmpty());
        assertThat(questionId(id, 1)).isEqualTo(second);
        as(players.get(3), get("/api/v1/social/quizzes/" + id)).andExpect(jsonPath("$.questions", hasSize(4)));

        // Somebody else's edit does nothing.
        json(players.get(0), put("/api/v1/social/quizzes/" + id), "{\"questions\":" + THREE + "}")
                .andExpect(status().isNotFound());
        // Fewer questions: the last goes.
        json(author, put("/api/v1/social/quizzes/" + id), "{\"questions\":" + THREE + ",\"difficulty\":\"EASY\"}")
                .andExpect(jsonPath("$.questions", hasSize(3)))
                .andExpect(jsonPath("$.quiz.difficulty").value("EASY"));
    }

    @Test
    @DisplayName("five players' flags hide a quiz; offensive and spam also reach the moderators")
    void quizFlags() throws Exception {
        long film = title("MOVIE");
        long id = quiz(film, "");
        // Offensive needs no attempt: the questions show before anybody answers.
        flag(players.get(0), id, "{\"reason\":\"OFFENSIVE\",\"note\":\"rude\"}").andExpect(status().isNoContent());
        flag(players.get(1), id, "{\"reason\":\"DUPLICATE\"}").andExpect(status().isConflict());
        flag(players.get(1), id, "{\"reason\":\"WRONG_ANSWER\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_report WHERE reported_handle = ? AND subject = 'QUIZ'",
                Integer.class, authorHandle)).isEqualTo(1);
        flag(author, id, "{\"reason\":\"SPAM\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(SocialException.QUIZ_OWN.wire()));

        for (int i = 1; i < 4; i++) {
            take(players.get(i), id, "[0,0,1,0]");
            flag(players.get(i), id, "{\"reason\":\"SPOILER\"}").andExpect(status().isNoContent());
        }
        as(players.get(5), get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());
        flag(players.get(4), id, "{\"reason\":\"SPAM\"}").andExpect(status().isNoContent());
        as(players.get(5), get("/api/v1/social/quizzes/" + id)).andExpect(status().isNotFound());
        as(players.get(5), get("/api/v1/social/quizzes").param("titleId", Long.toString(film)))
                .andExpect(jsonPath("$", hasSize(0)));
        as(author, get("/api/v1/social/quizzes/" + id))
                .andExpect(jsonPath("$.quiz.hidden").value(true))
                .andExpect(jsonPath("$.quizFlags", hasSize(3)));

        // Saving it unchanged settles nothing.
        json(author, put("/api/v1/social/quizzes/" + id), "{\"questions\":" + FOUR + "}")
                .andExpect(jsonPath("$.quiz.hidden").value(true))
                .andExpect(jsonPath("$.quizFlags", hasSize(3)));
        // A real change settles the spoiler flags; offensive and spam stay for a moderator, and two do not hide it.
        json(author, put("/api/v1/social/quizzes/" + id), "{\"questions\":" + FOUR.replace("What year?", "Which year?")
                + "}")
                .andExpect(jsonPath("$.quiz.hidden").value(false))
                .andExpect(jsonPath("$.quizFlags", hasSize(2)));
        as(players.get(5), get("/api/v1/social/quizzes/" + id)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("the shipped quizzes can be rated and flagged too, without a Friends profile")
    void officialRated() throws Exception {
        String stranger = bearer("stranger");
        long id = jdbc.queryForObject("SELECT id FROM quiz WHERE official_key = 'the-matrix'", Long.class);
        int n = jdbc.queryForObject("SELECT count(*) FROM quiz_question WHERE quiz_id = ?", Integer.class, id);
        take(stranger, id, "[" + "0,".repeat(n - 1) + "0]");
        rate(stranger, id, "{\"stars\":4,\"difficulty\":\"EASY\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.official").value(true))
                .andExpect(jsonPath("$.yourStars").value(4));
        flag(stranger, id, "{\"questionId\":" + questionId(id, 0) + ",\"reason\":\"UNCLEAR\"}")
                .andExpect(status().isNoContent());
        jdbc.update("DELETE FROM quiz_flag WHERE quiz_id = ?", id);
        jdbc.update("DELETE FROM quiz_rating WHERE quiz_id = ?", id);
    }
}
