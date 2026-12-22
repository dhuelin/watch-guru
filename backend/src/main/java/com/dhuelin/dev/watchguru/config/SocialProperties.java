package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * Following, profiles and the rest of the social features (#90).
 *
 * @param enabled           the switch for the whole feature. Off, every social
 *                          route but the status one answers 404 and the apps
 *                          show nothing social. On by default (decided
 *                          2026-12-02); it exists so the feature can be pulled
 *                          quickly, for instance while a moderation problem is
 *                          dealt with, without shipping new apps
 * @param guidelinesVersion the version of the community guidelines a user must
 *                          have accepted to take part. Raise it when the
 *                          guidelines change, and every app asks again
 * @param guidelinesUrl     where the guidelines are published
 * @param reservedHandles   handles nobody may take, because they would pass for
 *                          the app itself or its staff
 */
@ConfigurationProperties(prefix = "watch-guru.social")
public record SocialProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2") int guidelinesVersion,
        @DefaultValue("https://dhuelin.github.io/watch-guru/COMMUNITY-GUIDELINES.html") String guidelinesUrl,
        @DefaultValue({"admin", "administrator", "moderator", "mod", "support", "help", "staff", "team",
                "official", "watchguru", "watch_guru", "system", "root", "me", "null", "undefined",
                // The uptime check asks for this profile and expects "not found" (dhuelin/huelin-ops).
                "huelin_ops_check"})
        List<String> reservedHandles
) {
}
