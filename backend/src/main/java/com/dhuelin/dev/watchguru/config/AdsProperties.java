package com.dhuelin.dev.watchguru.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Whether the apps show their ad banner (#214). Off until Watch Guru has 100
 * monthly active accounts (tools/stats.sh, "active 30 d"), then switched on
 * by hand with {@code fly secrets set WATCH_GURU_ADS_ENABLED=true}: no app
 * release, the apps read it from {@code GET /api/v1/app-config}.
 *
 * @param enabled true to let the apps request ads; with false they start no
 *                ad SDK, show no iOS tracking prompt and request nothing
 */
@ConfigurationProperties(prefix = "watch-guru.ads")
public record AdsProperties(@DefaultValue("false") boolean enabled) {
}
