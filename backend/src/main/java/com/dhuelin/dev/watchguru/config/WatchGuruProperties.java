package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Activates binding for the application's own configuration records. */
@Configuration
@EnableConfigurationProperties({TmdbProperties.class, CatalogProperties.class, AuthProperties.class,
        AppleProperties.class,
        ImdbProperties.class, NotificationProperties.class, ImportProperties.class,
        PublicUrlProperties.class, TraktProperties.class, CredentialProperties.class,
        SocialProperties.class, PlexProperties.class, AppVersionProperties.class, AdsProperties.class,
        com.dhuelin.dev.watchguru.mail.MailProperties.class})
public class WatchGuruProperties {
}
