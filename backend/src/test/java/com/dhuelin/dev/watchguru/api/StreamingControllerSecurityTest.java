package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.security.SecurityConfig;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.streaming.repository.LinkedStreamingAccountRepository;
import com.dhuelin.dev.watchguru.streaming.repository.StreamingServiceRepository;
import com.dhuelin.dev.watchguru.streaming.service.AvailabilityService;
import com.dhuelin.dev.watchguru.streaming.service.StreamingServicePicker;
import com.dhuelin.dev.watchguru.config.TmdbProperties;
import com.dhuelin.dev.watchguru.support.TestAuth;
import com.dhuelin.dev.watchguru.tracking.domain.AppUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The reconcile endpoint rewrites a table every user shares. With no roles in
 * this service, "signed in" would mean anybody with a Google account, so it is
 * closed to everyone and the work happens on a schedule instead.
 */
@WebMvcTest(StreamingController.class)
@Import({SecurityConfig.class, TrustedIssuers.class, AccessTokenIssuer.class,
        StreamingControllerSecurityTest.TestAuthConfig.class})
class StreamingControllerSecurityTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAuthConfig {
        @Bean
        AuthProperties authProperties() {
            return TestAuth.properties();
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private StreamingServiceRepository services;
    @MockitoBean
    private LinkedStreamingAccountRepository linkedAccounts;
    @MockitoBean
    private AvailabilityService availability;
    @MockitoBean
    private StreamingServicePicker picker;
    @MockitoBean
    private TmdbProperties tmdbProperties;
    @MockitoBean
    private CurrentUserService currentUser;
    @MockitoBean
    private ApiMapper mapper;

    @Test
    @DisplayName("a signed-in user cannot reconcile the shared streaming-service table")
    void reconcileIsClosed() throws Exception {
        mvc.perform(post("/api/v1/streaming-services/reconcile").param("region", "DE").with(jwt()))
                .andExpect(status().isForbidden());

        verify(availability, never()).reconcileServices(any());
    }

    @Test
    @DisplayName("the picker list is for the user's own country, upper-cased")
    void pickerUsesTheUsersCountry() throws Exception {
        AppUser user = new AppUser();
        user.setRegion("de");
        when(currentUser.require()).thenReturn(user);

        mvc.perform(get("/api/v1/me/streaming-services").with(jwt())).andExpect(status().isOk());

        verify(picker).forRegion("DE");
    }

    @Test
    @DisplayName("the history asks for the services of the user's own viewings too")
    void theHistoryGetsItsOwnServicesToo() throws Exception {
        AppUser user = mock(AppUser.class);
        when(user.getId()).thenReturn(7L);
        when(user.getRegion()).thenReturn("DE");
        when(currentUser.require()).thenReturn(user);

        mvc.perform(get("/api/v1/me/streaming-services").param("withHistory", "true").with(jwt()))
                .andExpect(status().isOk());

        verify(picker).forHistory("DE", 7L);
    }

    @Test
    @DisplayName("a user with no country gets the default country's picker list")
    void pickerFallsBackToTheDefaultCountry() throws Exception {
        AppUser user = new AppUser();
        user.setRegion(" ");
        when(currentUser.require()).thenReturn(user);
        when(tmdbProperties.defaultRegion()).thenReturn("US");

        mvc.perform(get("/api/v1/me/streaming-services").with(jwt())).andExpect(status().isOk());

        verify(picker).forRegion("US");
    }
}
