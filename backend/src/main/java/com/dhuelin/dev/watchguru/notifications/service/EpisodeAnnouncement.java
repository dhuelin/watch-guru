package com.dhuelin.dev.watchguru.notifications.service;

import com.dhuelin.dev.watchguru.catalog.domain.Episode;
import com.dhuelin.dev.watchguru.common.Words;

import java.util.List;

/**
 * One series' worth of new episodes, and what to say about them.
 *
 * <p>Grouped per series on purpose. Three episodes of one show dropping at
 * once is one event to a person, and three pushes for it is how an app gets
 * muted; six shows returning on the same night is six events, and folding them
 * into "you have 9 new episodes" throws away the only thing that makes a
 * notification worth opening -- which show.
 *
 * @param episodes in broadcast order; never empty
 * @param stillUrl the first episode's still, already resolved to a full URL --
 *                 the raw provider path would render as a broken image
 */
public record EpisodeAnnouncement(Long titleId, String titleName, List<Episode> episodes, String stillUrl) {

    public EpisodeAnnouncement {
        if (episodes == null || episodes.isEmpty()) {
            throw new IllegalArgumentException("an announcement with no episodes is not an announcement");
        }
        episodes = List.copyOf(episodes);
    }

    /** The episode a tap should open: the first new one, not the last. */
    public Episode firstEpisode() {
        return episodes.getFirst();
    }

    /** As the catalogue has it, in English. */
    public PushMessage toMessage() {
        return toMessage(null, null, null);
    }

    /**
     * The message in the language of one device (#422).
     *
     * @param language    an ISO 639-1 code; null for English
     * @param series      the series' name in it, or null for the catalogue's
     * @param episodeName the first episode's name in it, or null likewise
     */
    public PushMessage toMessage(String language, String series, String episodeName) {
        String title = series == null || series.isBlank() ? titleName : series;
        String name = episodeName == null || episodeName.isBlank() ? firstEpisode().getName() : episodeName;
        return new PushMessage(title, body(language, name), deepLink(), stillUrl,
                "title-" + titleId, "episode-" + firstEpisode().getId());
    }

    private String body(String language, String name) {
        Episode first = firstEpisode();
        // Written as the apps write a place in a series (#347). As text: a
        // season is a name here, not a number to group into thousands.
        String place = Words.sayIn(language, "push.place",
                String.valueOf(first.getSeasonNumber()), String.valueOf(first.getEpisodeNumber()));
        if (episodes.size() == 1) {
            return name == null || name.isBlank()
                    ? Words.sayIn(language, "push.out", place)
                    : Words.sayIn(language, "push.named", place, name);
        }
        // The count, then where to start. Somebody three episodes behind wants
        // the first one, and the notification should already know that.
        return Words.sayIn(language, "push.several", episodes.size(), place);
    }

    private String deepLink() {
        return "watchguru://titles/" + titleId + "/episodes/" + firstEpisode().getId();
    }
}
