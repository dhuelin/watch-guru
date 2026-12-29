package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.security.SecurityConfig;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.TestAuth;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Apple's form POST as it arrives from a browser: no bearer token, and every
 * value attacker-controlled.
 */
@WebMvcTest(AppleCallbackController.class)
@Import({SecurityConfig.class, TrustedIssuers.class, AccessTokenIssuer.class,
        ApiExceptionHandler.class, AppleCallbackControllerTest.TestAuthConfig.class})
class AppleCallbackControllerTest {

    private static final String STATE = "abcdefghijklmnop0123456789_-";
    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl";

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAuthConfig {
        @Bean
        AuthProperties authProperties() {
            return TestAuth.properties();
        }
    }

    @Autowired
    private MockMvc mvc;

    @Test
    @DisplayName("hands the token, state and user on to the app without a bearer token")
    void redirectsToTheApp() throws Exception {
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE)
                        .param("code", "c0de.0.abc-DEF_1")
                        .param("id_token", TOKEN)
                        .param("user", "{\"name\":{\"firstName\":\"Ada\",\"lastName\":\"Lovelace\"}}"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "intent://apple/callback?state=" + STATE
                        + "&id_token=" + TOKEN
                        + "&code=c0de.0.abc-DEF_1"
                        + "&user=%7B%22name%22%3A%7B%22firstName%22%3A%22Ada%22%2C%22lastName%22%3A%22Lovelace%22%7D%7D"
                        + "#Intent;scheme=watchguru;package=dev.huelin.watchguru;end"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    @DisplayName("a code in another shape is left out, and the sign-in goes on without it")
    void dropsAnOddCode() throws Exception {
        for (String odd : new String[] {"", "a b", "x&state=other", "c#Intent;package=evil", "a".repeat(1025)}) {
            mvc.perform(post("/api/v1/auth/apple/callback")
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .param("state", STATE)
                            .param("code", odd)
                            .param("id_token", TOKEN))
                    .andExpect(status().isSeeOther())
                    .andExpect(header().string("Location", "intent://apple/callback?state=" + STATE
                            + "&id_token=" + TOKEN
                            + "#Intent;scheme=watchguru;package=dev.huelin.watchguru;end"));
        }
    }

    @Test
    @DisplayName("passes a cancel on, so the app stops waiting")
    void passesErrorsOn() throws Exception {
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE)
                        .param("error", "user_cancelled_authorize"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location",
                        "intent://apple/callback?state=" + STATE + "&error=user_cancelled_authorize"
                        + "#Intent;scheme=watchguru;package=dev.huelin.watchguru;end"));
    }

    @Test
    @DisplayName("a debug build's state opens the debug app, and an oversized user is dropped")
    void debugBuildAndOversizedUser() throws Exception {
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE + ".debug")
                        .param("id_token", TOKEN)
                        .param("user", "x".repeat(3000)))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "intent://apple/callback?state=" + STATE + ".debug"
                        + "&id_token=" + TOKEN
                        + "#Intent;scheme=watchguru;package=dev.huelin.watchguru.debug;end"));
    }

    @Test
    @DisplayName("refuses an oversized token")
    void refusesOversizedToken() throws Exception {
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE)
                        .param("id_token", "a".repeat(9000) + ".b.c"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("refuses values that could change where the redirect goes")
    void refusesInjection() throws Exception {
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE + ".release")
                        .param("id_token", TOKEN))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE + "&id_token=x")
                        .param("id_token", TOKEN))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE)
                        .param("id_token", TOKEN + "&user=x"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE)
                        .param("error", "x&id_token=" + TOKEN))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/auth/apple/callback")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("state", STATE))
                .andExpect(status().isBadRequest());
    }
}
