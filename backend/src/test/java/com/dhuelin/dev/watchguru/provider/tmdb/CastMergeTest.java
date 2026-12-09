package com.dhuelin.dev.watchguru.provider.tmdb;

import com.dhuelin.dev.watchguru.provider.model.ProviderCastMember;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CastMergeTest {

    private static TmdbResponses.CastCredit film(long id, String name, String character, int order) {
        return new TmdbResponses.CastCredit(id, name, character, null, "/" + id + ".jpg", order);
    }

    @Test
    @DisplayName("one entry per person, at their first billing, parts joined")
    void mergesRepeatedPeople() {
        List<ProviderCastMember> cast = TmdbMetadataProvider.mergeCast(List.of(
                film(2, "George Scott", "Gen. Turgidson", 3),
                film(1, "Peter Sellers", "Mandrake", 0),
                film(1, "Peter Sellers", "President Muffley", 1),
                film(1, "Peter Sellers", "Dr. Strangelove", 2),
                film(3, "Sterling Hayden", null, 4)), 2);

        assertThat(cast).extracting(ProviderCastMember::personId).containsExactly(1L, 2L);
        assertThat(cast.getFirst().character()).isEqualTo("Mandrake / President Muffley / Dr. Strangelove");
    }

    @Test
    @DisplayName("a series' role is the one with the most episodes")
    void seriesRole() {
        var credit = new TmdbResponses.CastCredit(5L, "Bryan Cranston", null, List.of(
                new TmdbResponses.Role("Hank's friend", 1),
                new TmdbResponses.Role("Walter White", 62)), null, 0);

        assertThat(TmdbMetadataProvider.mergeCast(List.of(credit), 15))
                .singleElement()
                .extracting(ProviderCastMember::character)
                .isEqualTo("Walter White");
    }
}
