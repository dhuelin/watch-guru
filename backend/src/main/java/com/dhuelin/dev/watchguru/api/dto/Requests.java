package com.dhuelin.dev.watchguru.api.dto;

import com.dhuelin.dev.watchguru.taste.TasteGenre;
import com.dhuelin.dev.watchguru.taste.TasteKinds;
import com.dhuelin.dev.watchguru.taste.TasteVerdict;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.dhuelin.dev.watchguru.notifications.domain.DevicePlatform;
import com.dhuelin.dev.watchguru.security.password.DeviceProof;
import com.dhuelin.dev.watchguru.tracking.domain.WatchStatus;
import com.dhuelin.dev.watchguru.api.validation.CountryCode;
import com.dhuelin.dev.watchguru.api.validation.LanguageTag;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Request bodies for the write endpoints. */
public final class Requests {

    private Requests() {
    }

    /**
     * Longest a watchlist note may be. The column is unbounded text, and every
     * library listing returns the notes of every row, so without a cap one
     * account could make each of its own page loads arbitrarily large.
     */
    public static final int MAX_NOTES_LENGTH = 4000;

    /**
     * Partial profile update; any null field is left unchanged.
     *
     * <p>Replaces the old {@code CreateUser}. Accounts are no longer created by
     * a request: the first valid token provisions one, so email is not settable
     * here -- it is asserted by the identity provider and changing it locally
     * would decouple the account from the identity that owns it.
     */
    /**
     * A provider ID token being exchanged for a session.
     *
     * @param providerToken Apple's or Google's ID token, exactly as the
     *                      platform sign-in returned it
     * @param nonce         the random value the app made up for this sign-in.
     *                      The provider was given its SHA-256, as lowercase
     *                      hex, and put that in the token; the value itself is
     *                      sent only here. See {@code SessionService#exchange}
     */
    /** Sign in with an email address and a password (#213). */
    public record PasswordCredentials(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Size(max = 256) String password) {
    }

    /**
     * Sign up with an email address and a password (#213).
     *
     * @param challenge ties the mailed code to this app: the SHA-256, in
     *                  base64url without padding, of a random value the app
     *                  keeps and sends with the code ({@link DeviceProof})
     */
    public record PasswordSignUp(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Size(max = 256) String password,
            @NotBlank @Pattern(regexp = DeviceProof.CHALLENGE_PATTERN)
            @Schema(description = "SHA-256 of the verifier, base64url without padding (43 characters)")
            String challenge) {
    }

    /**
     * The six-digit code mailed to finish signing up (#213), with the
     * password the sign-up was started with and the value its challenge was
     * made from: the code counts only together with both.
     */
    public record VerifyEmail(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Size(max = 16) String code,
            @NotBlank @Size(max = 200) String password,
            @NotBlank @Pattern(regexp = DeviceProof.VERIFIER_PATTERN)
            @Schema(description = "The random value whose SHA-256 was sent as the challenge (43 to 128 characters)")
            String verifier) {
    }

    /**
     * An address that forgot its password (#213).
     *
     * @param challenge ties the mailed code to this app, as in {@link PasswordSignUp}
     */
    public record PasswordResetRequest(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Pattern(regexp = DeviceProof.CHALLENGE_PATTERN)
            @Schema(description = "SHA-256 of the verifier, base64url without padding (43 characters)")
            String challenge) {
    }

    /** The mailed code, the new password and the value the request's challenge was made from (#213). */
    public record PasswordReset(
            @NotBlank @Size(max = 320) String email,
            @NotBlank @Size(max = 16) String code,
            @NotBlank @Size(max = 256) String password,
            @NotBlank @Pattern(regexp = DeviceProof.VERIFIER_PATTERN)
            @Schema(description = "The random value whose SHA-256 was sent as the challenge (43 to 128 characters)")
            String verifier) {
    }

    public record ExchangeToken(
            @NotBlank @Size(max = 4096) String providerToken,
            @NotBlank @Size(min = 16, max = 128) String nonce,
            @Schema(description = "Apple's authorization code from the same sign-in. Not sent for Google.")
            String authorizationCode) {
    }

    /**
     * A refresh token being rotated or revoked.
     *
     * <p>In the body rather than the Authorization header: it is not a bearer
     * credential for the API, it is the input to one endpoint, and headers end
     * up in access logs far more often than bodies do.
     */
    public record RefreshSession(
            @NotBlank @Size(max = 512) String refreshToken) {
    }

    public record UpdateProfile(
            @Size(max = 128) String displayName,
            @CountryCode String region,
            @LanguageTag String language,
            @Size(max = 64) String timeZone
    ) {
    }

    /**
     * What Trakt handed back to the app at the end of an authorisation.
     *
     * @param code  Trakt's authorisation code, exchanged on the server
     * @param state the value issued when the flow started
     */
    public record CompleteTrakt(
            @NotBlank @Size(max = 512) String code,
            @NotBlank @Size(max = 128) String state) {
    }

    /** Turns two-way Watchlist sync with a provider on or off (#305). */
    public record SetWatchlistSync(
            @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Boolean enabled) {
    }

    /**
     * Asks whether a Plex sign-in has been approved yet, and finishes it if so.
     *
     * @param state the value issued when the sign-in started
     * @param pinId the PIN on plex.tv the sign-in is waiting on
     * @param code  that PIN's code
     */
    public record CompletePlex(
            @NotBlank @Size(max = 128) String state,
            @NotNull @Positive Long pinId,
            @NotBlank @Size(max = 128) String code) {
    }

    /** Adds a title by its provider id, importing it into the catalog first. */
    public record AddToWatchlist(
            @NotNull TitleType titleType,
            @NotNull @Positive Long providerId,
            WatchStatus status
    ) {
        public WatchStatus statusOrDefault() {
            return status == null ? WatchStatus.WATCHLIST : status;
        }
    }

    /**
     * Partial update; any null field is left unchanged.
     *
     * @param clearRating removes the rating. A flag rather than an explicit
     *                    null: both generated clients drop nil fields from the
     *                    body, so a null rating cannot be told apart from one
     *                    that was not sent.
     */
    public record UpdateWatchlistItem(
            WatchStatus status,
            @DecimalMin("0.0") @DecimalMax("10.0") BigDecimal rating,
            @Size(max = MAX_NOTES_LENGTH) String notes,
            Boolean clearRating
    ) {
        public boolean clearsRating() {
            return Boolean.TRUE.equals(clearRating);
        }

        /** Rating and clearing it at once has no single meaning. */
        @JsonIgnore
        @AssertTrue(message = "rating and clearRating cannot both be set")
        public boolean isRatingUnambiguous() {
            return rating == null || !clearsRating();
        }
    }

    /**
     * Marks everything up to and including one episode.
     *
     * @param watchedAt when it was watched; defaults to now. A single timestamp
     *                  for the whole run is deliberate -- the alternative is
     *                  inventing dates for episodes watched at unknown times.
     */
    public record MarkWatchedUpTo(
            @NotNull Long episodeId,
            Instant watchedAt
    ) {
    }

    /**
     * Marks every aired episode of one season.
     *
     * @param seasonNumber 0 for specials, which can be marked this way even
     *                     though "up to here" leaves them out: here the user
     *                     picked the season themselves
     * @param watchedAt    when it was watched; defaults to now, one timestamp
     *                     for the whole season as with {@link MarkWatchedUpTo}
     */
    public record MarkSeasonWatched(
            @NotNull Long titleId,
            @NotNull @Min(0) @Max(1000) Integer seasonNumber,
            Instant watchedAt
    ) {
    }

    /**
     * @param watchedAt when it was watched; now if omitted, so logging
     *                  something as you finish it stays one field
     * @param clientRef an id the app makes up for this viewing, so a retry it
     *                  cannot tell from a first attempt is not a second
     *                  viewing. Optional: a client that does not retry does not
     *                  need one.
     */
    public record LogMovieWatched(
            @NotNull Long titleId,
            Instant watchedAt,
            Long streamingServiceId,
            @Size(max = 64) String clientRef
    ) {
    }

    /** @param clientRef as on {@link LogMovieWatched}. */
    public record LogEpisodeWatched(
            @NotNull Long episodeId,
            Instant watchedAt,
            Long streamingServiceId,
            @Size(max = 64) String clientRef
    ) {
    }

    /**
     * Registers this install for push notifications.
     *
     * <p>Sent on every launch, not only the first: APNs and FCM both reissue
     * tokens, and the app cannot tell when they have.
     *
     * @param timeZone the device's IANA zone, e.g. {@code Europe/Zurich}.
     *                 Optional, and the only route by which the server learns
     *                 it: an account starts on UTC, nothing else sets it, and
     *                 without it "do not notify anybody at 3am" means 3am in
     *                 Greenwich for every user on earth
     */
    public record RegisterDevice(
            @NotBlank @Size(max = 512) String token,
            @NotNull DevicePlatform platform,
            @Size(max = 64) String timeZone
    ) {
    }

    /** The global notification switch. */
    public record UpdateNotificationSettings(
            @NotNull Boolean enabled
    ) {
    }

    /** Whether one series may produce new-episode notifications. */
    public record UpdateSeriesNotification(
            @NotNull Boolean newEpisodes
    ) {
    }

    /**
     * A file to be read, before anything is written.
     *
     * <p>The contents rather than a multipart upload: these files are small
     * text exports, both generated clients handle JSON without extra work, and
     * a preview that is not stored server-side has nothing to stream.
     */
    public record PreviewImport(
            // Ten million: a TV Time series export is around seven megabytes.
            // Either this or contentBase64.
            @Size(max = 10_000_000) String content,
            // True from a client that will ask for the next batch itself:
            // rows then come only with the last one. See ImportService#start.
            Boolean stepwise,
            // What the picked file was called. Letterboxd's watchlist.csv has
            // the columns of its watched.csv; the name tells them apart.
            @Size(max = 255) String fileName,
            // A ZIP (Letterboxd's export), base64-encoded, instead of content.
            @Size(max = 10_000_000) String contentBase64,
            // True from a client that fetches the rows page by page once
            // matching is done; only together with stepwise.
            Boolean paged
    ) {
        public PreviewImport(String content) {
            this(content, null, null, null, null);
        }
    }

    /**
     * The rows a user agreed to after seeing the preview.
     *
     * <p>Sent back rather than held server-side between the two calls: a parked
     * import would be one more thing to expire and clean up, and the file
     * belongs to the user anyway.
     */
    public record CommitImport(
            // @Valid on the element, not only the list: without it the
            // constraints below are never checked, and a row with no title id
            // reaches the writer as a 500 rather than a 400.
            @NotNull @Size(max = 10_000) List<@Valid ImportSelection> rows
    ) {
    }

    /**
     * One accepted row.
     *
     * @param sourceRef  the reference from the preview; it is what makes a
     *                   repeated import write nothing the second time
     * @param titleId    the title to record against -- the preview's match, or
     *                   the one the user picked for an ambiguous row
     * @param episodeId  the episode, for an episode row the preview placed
     * @param seasonNumber  from the preview, for an episode row. With one of
     *                   the next two it says that the row is an episode where
     *                   there is no episodeId: the user picked the series, and
     *                   the episode is looked for in it (#445)
     * @param episodeNumber as in the preview
     * @param episodeName as in the preview
     * @param titleText  what the file called it, for the failure summary
     * @param watchedAt  the date from the file; today if absent
     * @param rating     the rating from the file, 0-10. Sent back rather than
     *                   remembered server-side for the same reason as the rest
     *                   of the row -- and without it, an IMDb or Letterboxd
     *                   import would drop every rating it had just shown the
     *                   user in the preview
     */
    public record ImportSelection(
            // Longer than origin_ref's 255: a list row's ref carries its
            // list's name, percent-encoded (#256), and is never stored.
            @NotBlank @Size(max = ImportRow.LIST_REF_MAX) String sourceRef,
            @NotNull Long titleId,
            Long episodeId,
            Integer seasonNumber,
            Integer episodeNumber,
            @Size(max = ImportRow.TEXT_MAX) String episodeName,
            @Size(max = ImportRow.TEXT_MAX) String titleText,
            // Date or date-time; see LenientLocalDateDeserializer for why the
            // server has to take both from its own generated clients.
            @JsonDeserialize(using = LenientLocalDateDeserializer.class) LocalDate watchedAt,
            @DecimalMin("0.0") @DecimalMax("10.0") BigDecimal rating
    ) {
        /** Only a list row's reference is longer than what a viewing is kept under. No preview gives another. */
        @JsonIgnore
        @AssertTrue(message = "sourceRef is too long for a row that is not of a list")
        public boolean isSourceRefOfItsLength() {
            return sourceRef == null || sourceRef.length() <= ImportRow.REF_MAX
                    || sourceRef.startsWith(ImportRow.LIST_REF_PREFIX);
        }
    }

    /**
     * Connecting a media server.
     *
     * @param accountName the account on that server whose viewing should be
     *                    recorded. Required for Jellyfin and Emby, whose
     *                    webhooks are configured once for the whole server and
     *                    fire for everybody on it; optional for Plex, which
     *                    says whose account played something. On a shared
     *                    server it is the only thing keeping a housemate's
     *                    evening out of this user's history
     */
    public record ConnectMediaServer(
            @Size(max = 128) String accountName
    ) {
    }

    /**
     * What the person thought of a viewing. Replaces all three: the sheet
     * always sends what it shows, and null clears.
     *
     * @param rating 1 to 10 (five half-stars), or null for none
     * @param note   at most 500 characters; blank is stored as none
     */
    public record ReviewWatch(
            @Min(1) @Max(10) Integer rating,
            com.dhuelin.dev.watchguru.tracking.domain.WatchMood mood,
            @Size(max = 500) String note
    ) {
    }

    /**
     * Correcting one history entry (#22).
     *
     * <p>Both fields optional, and null means "leave it alone" rather than
     * "clear it": a client that only meant to move the date must not wipe which
     * service it was watched on by omitting it.
     *
     * @param watchedAt          when it was really watched. Moving it puts the
     *                           derived rows back in step -- the rewatch flags
     *                           and when the episode was last seen both follow
     *                           from the order of events
     * @param streamingServiceId where it was really watched
     */
    public record UpdateWatchEvent(
            Instant watchedAt,
            Long streamingServiceId
    ) {
    }

    /**
     * Creates or changes the caller's social profile.
     *
     * @param handle                    the @name, 3 to 30 letters, digits or
     *                                  underscores; a leading @ is ignored
     * @param name                      the name shown beside it
     * @param acceptedGuidelinesVersion the guidelines version the user agreed
     *                                  to in this form. Required when creating
     *                                  a profile, or when the guidelines have
     *                                  changed since the last agreement
     */
    public record SaveSocialProfile(
            @NotBlank @Size(max = 31) String handle,
            @NotBlank @Size(max = 200) String name,
            @NotNull com.dhuelin.dev.watchguru.social.Visibility visibility,
            Integer acceptedGuidelinesVersion,
            @Schema(description = "Share what you watch with your followers. Left out, the setting stays as it is.")
            Boolean shareWatching,
            @Schema(description = "Show the profile on a public web page (#258). Left out, the setting stays as it is;"
                    + " a profile seen only by its owner never has one.")
            Boolean webProfile
    ) {
    }

    /** A title to recommend to some of one's followers. */
    public record Recommend(
            @Schema(description = "Handles of the caller's followers to send it to, 1 to 20.")
            @NotNull @Size(min = 1, max = 20) java.util.List<@NotBlank @Size(max = 31) String> to,
            @NotNull Long titleId,
            // Looser than the 200 the schema states, so that a long note is
            // answered with the note_invalid code the apps explain rather than
            // a bare validation failure.
            @Schema(description = "Optional, at most 200 characters, one line.")
            @Size(max = 1000) String note
    ) {
    }

    /** A report about another user, for the moderators. */
    public record ReportUser(
            @NotNull com.dhuelin.dev.watchguru.social.ReportReason reason,
            @Size(max = 500) String note
    ) {
    }

    /**
     * A quiz about a title. Limits looser than the schema states are on
     * purpose, as for {@link Recommend}: what is too long is answered with
     * quiz_invalid, which the apps explain.
     */
    public record CreateQuiz(
            @NotNull Long titleId,
            @Schema(description = "3 to 15 questions.")
            @NotNull @Size(max = 30) List<@NotNull @Valid QuizQuestion> questions,
            @Schema(description = "How hard the author says it is; MEDIUM when left out.")
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty difficulty,
            @Schema(description = "Series only: the quiz is about seasons 1 to this. Left out for the whole series.")
            Integer upToSeason
    ) {
    }

    /** A quiz changed by its author (#151). */
    public record UpdateQuiz(
            @Schema(description = "3 to 15 questions.")
            @NotNull @Size(max = 30) List<@NotNull @Valid QuizQuestion> questions,
            @Schema(description = "How hard the author says it is; unchanged when left out.")
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty difficulty,
            @Schema(description = "Series only: the quiz is about seasons 1 to this. Left out for the whole series.")
            Integer upToSeason
    ) {
    }

    /** A player's verdict on a quiz they took (#151): either half, or both. */
    public record RateQuiz(
            @Schema(description = "1 to 5.") Integer stars,
            com.dhuelin.dev.watchguru.social.QuizStore.Difficulty difficulty
    ) {
    }

    /** A flag on a quiz, or on one question of it when questionId is given (#151). */
    public record FlagQuiz(
            Long questionId,
            @NotNull com.dhuelin.dev.watchguru.social.QuizStore.FlagReason reason,
            @Schema(description = "Optional, up to 200 characters, no links.")
            @Size(max = 1000) String note
    ) {
    }

    /** One question of a new quiz: 2 to 4 answers, one of them right. */
    public record QuizQuestion(
            @Schema(description = "1 to 200 characters, one line.")
            @NotNull @Size(max = 1000) String text,
            @Schema(description = "2 to 4 answers, each 1 to 80 characters, all different.")
            @NotNull @Size(max = 10) List<@NotNull @Size(max = 500) String> options,
            @Schema(description = "Index in options of the right answer.", requiredMode = Schema.RequiredMode.REQUIRED)
            int correct
    ) {
    }

    /** An attempt: for each question in order, the index of the answer chosen, or null to skip it. */
    public record AnswerQuiz(
            @NotNull @Size(max = 30) List<Integer> answers
    ) {
    }

    /** One card of the taste deck sorted (#120). */
    public record TasteSwipe(
            @NotNull com.dhuelin.dev.watchguru.catalog.domain.TitleType titleType,
            @NotNull @Positive Long providerId,
            @NotNull TasteVerdict verdict,
            /** The card's provider genre ids, as the deck sent them. */
            @jakarta.validation.constraints.Size(max = 10)
            List<@NotNull @Positive @jakarta.validation.constraints.Max(9_999_999) Long> genreIds,
            /** The card's title, for "Because you liked ..." on later cards. */
            @jakarta.validation.constraints.Size(max = 300) String title,
            /** A series swiped as seen that the person is still watching. */
            Boolean stillWatching
    ) {
    }

    /** The quick picks before the deck. */
    public record TastePreferences(
            @NotNull TasteKinds kinds,
            @NotNull @jakarta.validation.constraints.Size(max = 20)
            List<@NotNull TasteGenre> genres
    ) {
    }

    /**
     * The whole favourites list, in order: at most four titles, each once.
     * An empty list clears it.
     */
    public record SetFavourites(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull @Size(max = 4) List<@NotNull @Positive Long> titleIds
    ) {
    }

    /** A new custom list (#256). */
    public record CreateList(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Size(max = 100) String name,
            @Size(max = 500) String description
    ) {
    }

    /**
     * Partial update of a list; a null field is left as it is. An empty
     * description clears it. {@code shared} true makes a link anybody with it
     * can open; false takes it back, and the old link stops working.
     */
    public record UpdateList(
            @Size(max = 100) String name,
            @Size(max = 500) String description,
            Boolean shared
    ) {
        @JsonIgnore
        @AssertTrue(message = "name must not be blank")
        public boolean isNameValid() {
            return name == null || !name.isBlank();
        }
    }

    /**
     * A title to put at the end of a list: by its id, or, straight from a
     * search result, by its type and provider id. Adding a title that is on
     * the list already changes nothing.
     */
    public record AddListItem(
            @Positive Long titleId,
            TitleType titleType,
            @Positive Long providerId,
            @Size(max = 500) String note
    ) {
        @JsonIgnore
        @AssertTrue(message = "give either titleId, or titleType and providerId")
        public boolean isTitleGiven() {
            return titleId != null ? titleType == null && providerId == null
                    : titleType != null && providerId != null;
        }
    }

    /** The note on one title of a list; empty or null clears it. */
    public record UpdateListItem(
            @Size(max = 500) String note
    ) {
    }

    /** Every title on the list, once each, in the new order. */
    public record ReorderList(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            @NotNull @Size(max = ListLimits.MAX_ITEMS) List<@NotNull @Positive Long> titleIds
    ) {
    }

    /** Generous, so nobody meets them, but finite. */
    public static final class ListLimits {
        public static final int MAX_LISTS = 1000;
        public static final int MAX_ITEMS = 5000;

        private ListLimits() {
        }
    }
}
