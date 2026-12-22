package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.config.AdsProperties;
import com.dhuelin.dev.watchguru.config.AppVersionProperties;
import com.dhuelin.dev.watchguru.config.AuthProperties;
import com.dhuelin.dev.watchguru.security.SecurityConfig;
import com.dhuelin.dev.watchguru.security.TrustedIssuers;
import com.dhuelin.dev.watchguru.security.session.AccessTokenIssuer;
import com.dhuelin.dev.watchguru.support.TestAuth;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The update prompt's source (#327): public, cached, and never sends a malformed version. */
@WebMvcTest(AppConfigController.class)
@Import({SecurityConfig.class, TrustedIssuers.class, AccessTokenIssuer.class, AppConfigControllerTest.Config.class})
@TestPropertySource(properties = {
        "watch-guru.app-versions.ios.minimum=1.2.0",
        "watch-guru.app-versions.ios.recommended=1.3",
        "watch-guru.app-versions.ios.store-url=https://apps.apple.com/app/id123",
        "watch-guru.app-versions.android.minimum=1.2.0-beta",
        "watch-guru.app-versions.android.recommended=",
})
class AppConfigControllerTest {

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AppVersionProperties.class, AdsProperties.class,
            com.dhuelin.dev.watchguru.mail.MailProperties.class})
    static class Config {
        @Bean
        AuthProperties authProperties() {
            return TestAuth.properties();
        }
    }

    @Autowired
    private MockMvc mvc;

    @Test
    @DisplayName("answers without signing in, cached for a few minutes")
    void publicAndCached() throws Exception {
        mvc.perform(get("/api/v1/app-config"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(jsonPath("$.ios.minimumVersion").value("1.2.0"))
                .andExpect(jsonPath("$.ios.recommendedVersion").value("1.3"))
                .andExpect(jsonPath("$.ios.storeUrl").value("https://apps.apple.com/app/id123"))
                // Off unless switched on (#214).
                .andExpect(jsonPath("$.ads").value(false))
                // No mail key in tests, so email sign-in stays hidden (#213).
                .andExpect(jsonPath("$.emailSignIn").value(false));
    }

    @Test
    @DisplayName("a malformed or blank version is left out rather than locking anyone out")
    void malformedIsDropped() throws Exception {
        mvc.perform(get("/api/v1/app-config"))
                .andExpect(jsonPath("$.android.minimumVersion").doesNotExist())
                .andExpect(jsonPath("$.android.recommendedVersion").doesNotExist())
                .andExpect(jsonPath("$.android.storeUrl").doesNotExist());
    }

    @Test
    void versionFormat() {
        assertThat(AppConfigController.version("1")).isEqualTo("1");
        assertThat(AppConfigController.version(" 2.10.3 ")).isEqualTo("2.10.3");
        assertThat(AppConfigController.version("1.2.3.4")).isNull();
        assertThat(AppConfigController.version("v1.2")).isNull();
        assertThat(AppConfigController.version(null)).isNull();
    }

    @Test
    void storeUrlMustBeAStore() {
        assertThat(AppConfigController.storeUrl("https://apps.apple.com/app/id1")).isEqualTo("https://apps.apple.com/app/id1");
        assertThat(AppConfigController.storeUrl("https://play.google.com/store/apps/details?id=x")).isNotNull();
        assertThat(AppConfigController.storeUrl("http://apps.apple.com/app/id1")).isNull();
        assertThat(AppConfigController.storeUrl("https://evil.example/app")).isNull();
        assertThat(AppConfigController.storeUrl("not a url")).isNull();
    }
}
