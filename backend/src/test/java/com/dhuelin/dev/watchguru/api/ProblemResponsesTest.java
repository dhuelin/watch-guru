package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.common.ProblemCode;
import com.dhuelin.dev.watchguru.social.SocialException;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every refusal is a problem response, whoever raised it (#476). */
@ExtendWith(OutputCaptureExtension.class)
class ProblemResponsesTest {

    @RestController
    static class Raising {

        @GetMapping("/paged")
        String paged(@RequestParam int page) {
            return "page " + page;
        }

        @PostMapping("/body")
        String body(@RequestBody Map<String, String> body) {
            return "read";
        }

        @GetMapping("/refused")
        String refused() {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown title");
        }

        @GetMapping("/social")
        String social() {
            throw new SocialException(HttpStatus.CONFLICT, SocialException.HANDLE_TAKEN, "That handle is taken.");
        }

        @GetMapping("/broken")
        String broken() {
            throw new IllegalStateException("somebody@example.com");
        }

        @GetMapping("/unwritable")
        Map<String, Object> unwritable() {
            return Map.of("value", new Object() {
                public String getName() {
                    throw new IllegalStateException("a broken getter");
                }
            });
        }

        @GetMapping("/half-written")
        void halfWritten(HttpServletResponse response) throws IOException {
            response.flushBuffer();
            throw new HttpMessageNotWritableException("a broken getter");
        }

        @GetMapping("/gone")
        void gone() {
            throw new HttpMessageNotWritableException("Could not write", new IOException("Broken pipe"));
        }

        @GetMapping("/denied")
        String denied() {
            throw new AccessDeniedException("not yours");
        }

        @GetMapping("/half")
        void half(HttpServletResponse response) throws IOException {
            response.getWriter().write("half an export");
            response.flushBuffer();
            throw new IllegalStateException("the disk went");
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Raising())
            .setControllerAdvice(new ApiExceptionHandler()).build();

    @Test
    @DisplayName("what Spring refuses itself")
    void springsOwn() throws Exception {
        mvc.perform(get("/paged").param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value(containsString("page")));
        mvc.perform(get("/paged"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("page")));
        mvc.perform(post("/body").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mvc.perform(post("/body").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    @DisplayName("a controller's refusal keeps its message")
    void keepsTheMessage() throws Exception {
        mvc.perform(get("/refused"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown title"));
    }

    @Test
    @DisplayName("the code is the word the installed apps know")
    void code() throws Exception {
        mvc.perform(get("/social"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("handle_taken"));
        assertThat(ProblemCode.values()).extracting(ProblemCode::wire).contains(
                "busy", "invalid_credentials", "invalid_code", "invalid_email", "weak_password", "too_many_attempts",
                "too_many_codes", "account_conflict", "not_available", "social_disabled", "social_profile_required",
                "guidelines_not_accepted", "handle_taken", "handle_invalid", "content_not_allowed", "user_not_found",
                "not_yourself", "profile_hidden", "social_banned", "too_many_follows", "too_many_reports",
                "too_many_recommendations", "recipients_invalid", "note_invalid", "title_not_found",
                "recommendation_not_found", "profile_private", "quiz_not_found", "quiz_invalid", "too_many_quizzes",
                "quiz_own", "quiz_not_taken", "connections_private", "name_invalid");
    }

    @Test
    @DisplayName("anything unexpected is a plain 500 that gives nothing away")
    void unexpected(CapturedOutput output) throws Exception {
        mvc.perform(get("/broken"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(content().string(not(containsString("example.com"))));
        assertThat(output).contains("A request failed: /broken");
    }

    @Test
    @DisplayName("an answer that cannot be written is logged, not only answered")
    void unwritable(CapturedOutput output) throws Exception {
        mvc.perform(get("/unwritable")).andExpect(status().isInternalServerError());
        assertThat(output).contains("A request failed: /unwritable").contains("a broken getter");
    }

    @Test
    @DisplayName("Spring Security's refusals are left to it")
    void security() {
        assertThatThrownBy(() -> mvc.perform(get("/denied"))).hasRootCauseInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("half an answer is broken off, not ended as if it were whole")
    void halfAnAnswer() {
        assertThatThrownBy(() -> mvc.perform(get("/half"))).hasRootCauseMessage("the disk went");
        assertThatThrownBy(() -> mvc.perform(get("/half-written"))).hasRootCauseMessage("a broken getter");
    }

    @Test
    @DisplayName("a client that hung up is not a failure to look into")
    void hungUp(CapturedOutput output) throws Exception {
        mvc.perform(get("/gone"));
        assertThat(output).doesNotContain("A request failed");
    }
}
