package com.dhuelin.dev.watchguru.streaming.plex;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Reading which title a Plex library item is from the ids it carries. */
class PlexExternalIdsTest {

    @Test
    @DisplayName("the current agents' tmdb and imdb ids are read")
    void readsCurrentAgents() {
        var ids = PlexResponses.ExternalIds.of(item("plex://show/5d9c086c46115600200aa2fe",
                "imdb://tt0903747", "tmdb://1396", "tvdb://81189"));

        assertThat(ids.tmdbId()).isEqualTo(1396L);
        assertThat(ids.imdbId()).isEqualTo("tt0903747");
    }

    @Test
    @DisplayName("the legacy agents' ids are read from the item's own guid")
    void readsLegacyAgents() {
        assertThat(PlexResponses.ExternalIds.of(item("com.plexapp.agents.themoviedb://1396?lang=en")).tmdbId())
                .isEqualTo(1396L);
        assertThat(PlexResponses.ExternalIds.of(item("com.plexapp.agents.imdb://tt0133093?lang=en")).imdbId())
                .isEqualTo("tt0133093");
    }

    @Test
    @DisplayName("ids it cannot use, and malformed ones, are ignored rather than fatal")
    void ignoresOthers() {
        var ids = PlexResponses.ExternalIds.of(item("com.plexapp.agents.thetvdb://81189/1/1?lang=en",
                "plex://show/abc", "", "x", null, "tmdb://", "tmdb://12a", "imdb://nope"));

        assertThat(ids).isEqualTo(PlexResponses.ExternalIds.NONE);
        assertThat(PlexResponses.ExternalIds.of(null)).isEqualTo(PlexResponses.ExternalIds.NONE);
        assertThat(PlexResponses.ExternalIds.of(new PlexResponses.LibraryItem(null, null)))
                .isEqualTo(PlexResponses.ExternalIds.NONE);
    }

    private static PlexResponses.LibraryItem item(String guid, String... guids) {
        List<PlexResponses.Guid> list = Arrays.stream(guids).map(PlexResponses.Guid::new).toList();
        return new PlexResponses.LibraryItem(guid, list);
    }
}
