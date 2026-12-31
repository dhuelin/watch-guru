package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.support.TestIds;
import com.dhuelin.dev.watchguru.catalog.domain.Title;
import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.catalog.repository.TitleRepository;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Custom lists (#256): made, filled, reordered, shared, private to their owner. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PostgresTestConfig.class)
class ListsOverHttpTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccessTokenIssuer tokens;
    @Autowired
    private AppUserRepository users;
    @Autowired
    private TitleRepository titles;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final ObjectMapper json = new ObjectMapper();
    private AppUser user;
    private AppUser other;
    private String bearer;
    private String otherBearer;
    private Title a;
    private Title b;
    private Title c;

    @BeforeEach
    void setUp() {
        long seed = System.nanoTime();
        user = users.save(new AppUser("list-" + seed + "@example.com", "Lister"));
        other = users.save(new AppUser("list-other-" + seed + "@example.com", "Other"));
        a = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Alpha " + seed));
        b = titles.save(new Title(TestIds.next(), TitleType.TV_SERIES, "Beta " + seed));
        c = titles.save(new Title(TestIds.next(), TitleType.MOVIE, "Gamma " + seed));
        bearer = "Bearer " + tokens.issue(user, Instant.now()).token();
        otherBearer = "Bearer " + tokens.issue(other, Instant.now()).token();
    }

    private MockHttpServletRequestBuilder as(String who, MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, who).contentType(MediaType.APPLICATION_JSON);
    }

    private long createList(String name) throws Exception {
        String body = mvc.perform(as(bearer, post("/api/v1/me/lists"))
                        .content("{\"name\":\"" + name + "\",\"description\":\"  \"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.description").doesNotExist())
                .andExpect(jsonPath("$.shareToken").doesNotExist())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asLong();
    }

    private void add(long listId, Title title) throws Exception {
        mvc.perform(as(bearer, post("/api/v1/me/lists/" + listId + "/items"))
                        .content("{\"titleId\":" + title.getId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.titleId").value(title.getId()));
    }

    @Test
    @DisplayName("makes a list, adds titles in order, and adding twice changes nothing")
    void makesAndFills() throws Exception {
        long id = createList("Christmas films");
        add(id, a);
        add(id, b);
        add(id, a);

        mvc.perform(as(bearer, get("/api/v1/me/lists/" + id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].titleId").value(a.getId()))
                .andExpect(jsonPath("$.items[1].titleId").value(b.getId()))
                .andExpect(jsonPath("$.items[1].titleType").value("TV_SERIES"));

        mvc.perform(as(bearer, get("/api/v1/me/lists")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].itemCount").value(2))
                .andExpect(jsonPath("$[0].containsTitle").doesNotExist());
        mvc.perform(as(bearer, get("/api/v1/me/lists?titleId=" + c.getId())))
                .andExpect(jsonPath("$[0].containsTitle").value(false));
        mvc.perform(as(bearer, get("/api/v1/me/lists?titleId=" + b.getId())))
                .andExpect(jsonPath("$[0].containsTitle").value(true));
    }

    @Test
    @DisplayName("reorders with every title once, and refuses an order that no longer matches")
    void reorders() throws Exception {
        long id = createList("Best of 2026");
        add(id, a);
        add(id, b);
        add(id, c);

        mvc.perform(as(bearer, put("/api/v1/me/lists/" + id + "/order"))
                        .content("{\"titleIds\":[" + c.getId() + "," + a.getId() + "," + b.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].titleId").value(c.getId()))
                .andExpect(jsonPath("$.items[1].titleId").value(a.getId()))
                .andExpect(jsonPath("$.items[2].titleId").value(b.getId()));

        mvc.perform(as(bearer, put("/api/v1/me/lists/" + id + "/order"))
                        .content("{\"titleIds\":[" + a.getId() + "," + b.getId() + "]}"))
                .andExpect(status().isConflict());
        mvc.perform(as(bearer, put("/api/v1/me/lists/" + id + "/order"))
                        .content("{\"titleIds\":[" + a.getId() + "," + a.getId() + "," + b.getId() + "]}"))
                .andExpect(status().isBadRequest());

        // A title added after a reorder goes to the end.
        mvc.perform(as(bearer, delete("/api/v1/me/lists/" + id + "/items/" + a.getId())))
                .andExpect(status().isNoContent());
        add(id, a);
        mvc.perform(as(bearer, get("/api/v1/me/lists/" + id)))
                .andExpect(jsonPath("$.items[0].titleId").value(c.getId()))
                .andExpect(jsonPath("$.items[2].titleId").value(a.getId()));
    }

    @Test
    @DisplayName("notes, renames and an empty description clears it")
    void notesAndRenames() throws Exception {
        long id = createList("Films");
        mvc.perform(as(bearer, post("/api/v1/me/lists/" + id + "/items"))
                        .content("{\"titleId\":" + a.getId() + ",\"note\":\" Watch with Sam \"}"))
                .andExpect(jsonPath("$.note").value("Watch with Sam"));
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id + "/items/" + a.getId()))
                        .content("{\"note\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.note").doesNotExist());

        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id))
                        .content("{\"name\":\"Cosy films\",\"description\":\"For winter\"}"))
                .andExpect(jsonPath("$.name").value("Cosy films"))
                .andExpect(jsonPath("$.description").value("For winter"));
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"description\":\"\"}"))
                .andExpect(jsonPath("$.name").value("Cosy films"))
                .andExpect(jsonPath("$.description").doesNotExist());
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"name\":\"  \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id + "/items/" + b.getId()))
                .content("{\"note\":\"not on it\"}")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("somebody else's list does not exist for them")
    void privateToOwner() throws Exception {
        long id = createList("Mine");
        add(id, a);
        mvc.perform(as(otherBearer, get("/api/v1/me/lists/" + id))).andExpect(status().isNotFound());
        mvc.perform(as(otherBearer, post("/api/v1/me/lists/" + id + "/items"))
                .content("{\"titleId\":" + b.getId() + "}")).andExpect(status().isNotFound());
        mvc.perform(as(otherBearer, delete("/api/v1/me/lists/" + id))).andExpect(status().isNotFound());
        mvc.perform(as(otherBearer, patch("/api/v1/me/lists/" + id + "/items/" + a.getId()))
                .content("{\"note\":\"mine now\"}")).andExpect(status().isNotFound());
        mvc.perform(as(otherBearer, delete("/api/v1/me/lists/" + id + "/items/" + a.getId())))
                .andExpect(status().isNotFound());
        mvc.perform(as(otherBearer, get("/api/v1/me/lists"))).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(as(bearer, get("/api/v1/me/lists/" + id))).andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    @DisplayName("a shared link opens the list; taking the share back closes it for good")
    void sharesByLink() throws Exception {
        long id = createList("Shared");
        add(id, a);
        String body = mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"shared\":true}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(body).get("shareToken").asString();
        assertThat(token).hasSizeGreaterThanOrEqualTo(20);

        // Sharing again keeps the same link.
        String again = mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"shared\":true}"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(again).get("shareToken").asString()).isEqualTo(token);

        // Without a Friends profile the owner stays nameless: the account
        // name comes from Apple or Google and is often a legal name.
        String shared = mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Shared"))
                .andExpect(jsonPath("$.ownerName").doesNotExist())
                .andExpect(jsonPath("$.own").value(false))
                .andExpect(jsonPath("$.items[0].titleId").value(a.getId()))
                .andReturn().getResponse().getContentAsString();
        assertThat(shared).doesNotContain("Lister");

        String handle = "lister" + (System.nanoTime() % 1_000_000);
        jdbc.update("""
                insert into social_profile (user_id, handle, name, visibility, guidelines_version,
                                            guidelines_accepted_at, created_at, updated_at)
                values (?, ?, 'Lists by Lou', 'EVERYONE', 1, now(), now(), now())""", user.getId(), handle);
        mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token)))
                .andExpect(jsonPath("$.ownerName").value("Lists by Lou"))
                .andExpect(jsonPath("$.ownerHandle").value(handle));

        // Somebody a moderator hid shares with nobody, but keeps their own lists.
        jdbc.update("insert into social_sanction (user_id, hidden_at, created_at) values (?, now(), now())",
                user.getId());
        mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token))).andExpect(status().isNotFound());
        mvc.perform(as(bearer, get("/api/v1/lists/shared/" + token))).andExpect(status().isOk());
        jdbc.update("delete from social_sanction where user_id = ?", user.getId());

        // A block either way closes the link for the two of them.
        jdbc.update("insert into user_block (blocker_id, blocked_id, created_at) values (?, ?, now())",
                user.getId(), other.getId());
        mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token))).andExpect(status().isNotFound());
        jdbc.update("delete from user_block where blocker_id = ?", user.getId());
        jdbc.update("insert into user_block (blocker_id, blocked_id, created_at) values (?, ?, now())",
                other.getId(), user.getId());
        mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token))).andExpect(status().isNotFound());
        jdbc.update("delete from user_block where blocker_id = ?", other.getId());
        mvc.perform(as(bearer, get("/api/v1/lists/shared/" + token))).andExpect(jsonPath("$.own").value(true));

        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"shared\":false}"))
                .andExpect(jsonPath("$.shareToken").doesNotExist());
        mvc.perform(as(otherBearer, get("/api/v1/lists/shared/" + token))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/lists/shared/" + token)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("others see only the texts of a shared list that pass the word filter; the owner sees all")
    void filtersWhatOthersSee() throws Exception {
        long id = createList("Shared");
        add(id, a);
        add(id, b);
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id + "/items/" + a.getId()))
                .content("{\"note\":\"what a fuck\"}")).andExpect(status().isOk());
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id + "/items/" + b.getId()))
                .content("{\"note\":\"lovely\"}")).andExpect(status().isOk());
        String body = mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id))
                        .content("{\"shared\":true,\"description\":\"fuck this\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String url = "/api/v1/lists/shared/" + json.readTree(body).get("shareToken").asString();

        mvc.perform(as(otherBearer, get(url))).andExpect(status().isOk())
                .andExpect(jsonPath("$.description").doesNotExist())
                .andExpect(jsonPath("$.items[0].titleId").value(a.getId()))
                .andExpect(jsonPath("$.items[0].note").doesNotExist())
                .andExpect(jsonPath("$.items[1].note").value("lovely"));
        mvc.perform(as(bearer, get(url)))
                .andExpect(jsonPath("$.description").value("fuck this"))
                .andExpect(jsonPath("$.items[0].note").value("what a fuck"));

        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"name\":\"fuck you\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(bearer, patch("/api/v1/me/lists/" + id)).content("{\"description\":\"for the holidays\"}"))
                .andExpect(status().isOk());
        mvc.perform(as(otherBearer, get(url))).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("***"))
                .andExpect(jsonPath("$.description").value("for the holidays"));
        mvc.perform(as(bearer, get(url))).andExpect(jsonPath("$.name").value("fuck you"));
    }

    @Test
    @DisplayName("validates the title and deleting the list takes its items along")
    void validatesAndDeletes() throws Exception {
        long id = createList("Short-lived");
        mvc.perform(as(bearer, post("/api/v1/me/lists/" + id + "/items"))
                .content("{\"titleId\":" + Long.MAX_VALUE + "}")).andExpect(status().isBadRequest());
        mvc.perform(as(bearer, post("/api/v1/me/lists/" + id + "/items"))
                .content("{}")).andExpect(status().isBadRequest());
        mvc.perform(as(bearer, post("/api/v1/me/lists/" + id + "/items"))
                        .content("{\"titleId\":" + a.getId() + ",\"titleType\":\"MOVIE\",\"providerId\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as(bearer, post("/api/v1/me/lists")).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest());

        add(id, a);
        mvc.perform(as(bearer, delete("/api/v1/me/lists/" + id))).andExpect(status().isNoContent());
        mvc.perform(as(bearer, get("/api/v1/me/lists/" + id))).andExpect(status().isNotFound());
        JsonNode lists = json.readTree(mvc.perform(as(bearer, get("/api/v1/me/lists")))
                .andReturn().getResponse().getContentAsString());
        assertThat(lists.size()).isZero();
    }

    @Test
    @DisplayName("needs a signed-in user")
    void needsAuth() throws Exception {
        mvc.perform(get("/api/v1/me/lists")).andExpect(status().isUnauthorized());
    }
}
