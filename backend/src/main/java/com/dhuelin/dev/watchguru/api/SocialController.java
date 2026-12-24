package com.dhuelin.dev.watchguru.api;

import com.dhuelin.dev.watchguru.api.dto.Requests;
import com.dhuelin.dev.watchguru.api.dto.ApiMapper;
import com.dhuelin.dev.watchguru.api.dto.Responses;
import com.dhuelin.dev.watchguru.catalog.translation.ContentLanguage;
import com.dhuelin.dev.watchguru.security.CurrentUserService;
import com.dhuelin.dev.watchguru.social.SocialService;
import com.dhuelin.dev.watchguru.social.SocialStore;
import com.dhuelin.dev.watchguru.social.Visibility;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Profiles, following, blocking and reporting (#90).
 *
 * <p>People are addressed by handle, never by account id: the id is the key to
 * everything private about an account, and has no business in another user's
 * app. The rules about who may see whom are {@link SocialService}'s.
 */
@RestController
@RequestMapping("/api/v1/social")
public class SocialController {

    private final CurrentUserService currentUser;
    private final SocialService social;
    private final ApiMapper mapper;
    private final ContentLanguage language;

    public SocialController(CurrentUserService currentUser, SocialService social, ApiMapper mapper,
                            ContentLanguage language) {
        this.currentUser = currentUser;
        this.social = social;
        this.mapper = mapper;
        this.language = language;
    }

    /** Languages the community guidelines are translated into, besides English. */
    private static final java.util.Set<String> GUIDELINE_LANGUAGES = java.util.Set.of("de");

    /**
     * The guidelines in the app's language where a translation exists. The
     * language is the request's as ContentLanguage reads it, so it must also
     * be one of watch-guru.catalog.content-languages (it is: de):
     * {@code …/community-guidelines} becomes {@code …/community-guidelines.de}
     * (#99), and an older {@code COMMUNITY-GUIDELINES.html} becomes
     * {@code COMMUNITY-GUIDELINES.de.html}.
     */
    private String guidelinesUrl(String url) {
        return language.ofCurrentRequest()
                .filter(GUIDELINE_LANGUAGES::contains)
                .map(l -> url.endsWith(".html")
                        ? url.substring(0, url.length() - ".html".length()) + "." + l + ".html"
                        : url + "." + l)
                .orElse(url);
    }

    /** Whether social is offered, and the caller's own profile if they have one. */
    @GetMapping("/me")
    @Operation(operationId = "getSocialStatus")
    public Responses.SocialStatusResponse status() {
        SocialService.Status status = social.status(currentUser.require());
        return new Responses.SocialStatusResponse(status.enabled(), status.guidelinesVersion(),
                guidelinesUrl(status.guidelinesUrl()), status.profile().map(SocialController::own).orElse(null), status.banned());
    }

    /** Creates the caller's profile, or changes it. */
    @PutMapping("/me")
    @Operation(operationId = "saveSocialProfile")
    public Responses.OwnSocialProfileResponse save(@Valid @RequestBody Requests.SaveSocialProfile request) {
        return own(social.saveProfile(currentUser.require(), request.handle(), request.name(),
                request.visibility(), request.acceptedGuidelinesVersion(), request.shareWatching(),
                request.webProfile()));
    }

    /** Leaves: deletes the profile and every follow. The rest of the account is untouched. */
    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteSocialProfile")
    public void leave() {
        social.deleteProfile(currentUser.require());
    }

    @GetMapping("/users")
    @Operation(operationId = "searchSocialUsers")
    public List<Responses.SocialUserResponse> search(@RequestParam(name = "query") String query) {
        return users(social.search(currentUser.require(), query));
    }

    @GetMapping("/users/{handle}")
    @Operation(operationId = "getSocialProfile")
    public Responses.SocialProfileResponse profile(@PathVariable String handle) {
        SocialService.View view = social.view(currentUser.require(), handle);
        SocialStore.Profile p = view.profile();
        return new Responses.SocialProfileResponse(p.handle(), p.name(), view.counts().followers(),
                view.counts().following(), p.visibility() != Visibility.EVERYONE, view.following(),
                view.followsYou(), view.connectionsVisible(), view.self(), view.canFollow(),
                view.watchingVisible(), view.requestedYou());
    }

    /**
     * Whether a handle could be the caller's, for a hint while it is typed.
     * The same rules as saving the profile.
     */
    @GetMapping("/handles/{handle}")
    @Operation(operationId = "checkSocialHandle")
    public Responses.HandleCheckResponse checkHandle(@PathVariable String handle) {
        return new Responses.HandleCheckResponse(social.checkHandle(currentUser.require(), handle));
    }

    @GetMapping("/users/{handle}/followers")
    @Operation(operationId = "listSocialFollowers")
    public List<Responses.SocialUserResponse> followers(@PathVariable String handle,
                                                        @RequestParam(name = "page", defaultValue = "0") int page,
                                                        @Parameter(description = "Only people whose handle starts with"
                                                                + " this, or whose name has a word starting with each"
                                                                + " word of it, as in people search.")
                                                        @RequestParam(name = "q", required = false) String q) {
        return users(social.followers(currentUser.require(), handle, q, page));
    }

    @GetMapping("/users/{handle}/following")
    @Operation(operationId = "listSocialFollowing")
    public List<Responses.SocialUserResponse> following(@PathVariable String handle,
                                                        @RequestParam(name = "page", defaultValue = "0") int page,
                                                        @Parameter(description = "Only people whose handle starts with"
                                                                + " this, or whose name has a word starting with each"
                                                                + " word of it, as in people search.")
                                                        @RequestParam(name = "q", required = false) String q) {
        return users(social.following(currentUser.require(), handle, q, page));
    }

    /** Follows, or asks to; idempotent. */
    @PutMapping("/users/{handle}/follow")
    @Operation(operationId = "followUser")
    public Responses.FollowResponse follow(@PathVariable String handle) {
        return new Responses.FollowResponse(social.follow(currentUser.require(), handle));
    }

    /** Unfollows, or withdraws a request; idempotent. */
    @DeleteMapping("/users/{handle}/follow")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unfollowUser")
    public void unfollow(@PathVariable String handle) {
        social.unfollow(currentUser.require(), handle);
    }

    /** Removes somebody from the caller's followers without blocking them. */
    @DeleteMapping("/followers/{handle}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeFollower")
    public void removeFollower(@PathVariable String handle) {
        social.removeFollower(currentUser.require(), handle);
    }

    /**
     * What the people the caller follows have watched in the last 30 days,
     * newest first, from those who share it. Runs of episodes of one series
     * come as one entry.
     */
    @GetMapping("/feed")
    @Operation(operationId = "getSocialFeed")
    public Responses.FeedPageResponse feed(@RequestParam(name = "cursor", required = false) String cursor) {
        return page(social.feed(currentUser.require(), cursor));
    }

    /** One person's recent watching, on the same terms as the feed; one's own shows what followers see. */
    @GetMapping("/users/{handle}/watching")
    @Operation(operationId = "getSocialWatching")
    public Responses.FeedPageResponse watching(@PathVariable String handle,
                                               @RequestParam(name = "cursor", required = false) String cursor) {
        return page(social.watching(currentUser.require(), handle, cursor));
    }

    /** Likes a feed entry, by its {@code id}; 404 unless the caller's feed shows it. */
    @PutMapping("/viewings/{viewingId}/like")
    @Operation(operationId = "likeViewing")
    public Responses.LikesResponse like(@PathVariable long viewingId) {
        var likes = social.like(currentUser.require(), viewingId, true);
        return new Responses.LikesResponse(likes.count(), likes.liked());
    }

    /**
     * Likes on the caller's own viewings, newest first, 20 a page (#186).
     * Only the owner of a viewing learns who liked it.
     */
    @GetMapping("/likes")
    @Operation(operationId = "listLikes")
    public List<Responses.LikeActivityResponse> likes(@RequestParam(name = "page", defaultValue = "0") int page) {
        List<SocialService.LikeActivity> likes = social.likes(currentUser.require(), page);
        mapper.prefetchEvents(likes.stream().map(SocialService.LikeActivity::viewing).toList());
        return likes.stream().map(l -> mapper.toLikeActivity(user(l.person()), l.viewing(), l.likedAt())).toList();
    }

    /**
     * Clears the likes badge up to {@code through}, the newest like the app
     * showed, so one made meanwhile keeps it. Without it, up to now.
     */
    @PostMapping("/likes/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "markLikesSeen")
    public void likesSeen(@RequestParam(name = "through", required = false) java.time.Instant through) {
        social.likesSeen(currentUser.require(), through);
    }

    /** Who likes one of the caller's own feed cards, the whole binge; 404 for anybody else's. */
    @GetMapping("/viewings/{viewingId}/likers")
    @Operation(operationId = "listViewingLikers")
    public List<Responses.SocialUserResponse> likers(@PathVariable long viewingId) {
        return users(social.likers(currentUser.require(), viewingId));
    }

    /** Takes a like back; always allowed. */
    @DeleteMapping("/viewings/{viewingId}/like")
    @Operation(operationId = "unlikeViewing")
    public Responses.LikesResponse unlike(@PathVariable long viewingId) {
        var likes = social.like(currentUser.require(), viewingId, false);
        return new Responses.LikesResponse(likes.count(), likes.liked());
    }

    /**
     * People the caller follows who watched this title, newest first, on the
     * feed's terms. Empty for somebody not in Friends.
     */
    @GetMapping("/titles/{titleId}/watchers")
    @Operation(operationId = "getTitleWatchers")
    public Responses.TitleWatchersResponse titleWatchers(@PathVariable long titleId) {
        SocialService.Watchers found = social.titleWatchers(currentUser.require(), titleId);
        return new Responses.TitleWatchersResponse(found.total(), found.people().stream()
                .map(w -> new Responses.TitleWatcherResponse(
                        w.person().handle(), w.person().name(), w.lastWatchedAt(), w.episodes()))
                .toList());
    }

    private Responses.FeedPageResponse page(SocialService.Viewings viewings) {
        mapper.prefetchEvents(viewings.items().stream().map(SocialService.Viewing::latest).toList());
        return new Responses.FeedPageResponse(viewings.items().stream().map(mapper::toFeedItem).toList(),
                viewings.next());
    }

    /** Requests waiting for the caller's answer, newest first, 50 a page. */
    @GetMapping("/requests")
    @Operation(operationId = "listFollowRequests")
    public List<Responses.SocialUserResponse> requests(@RequestParam(name = "page", defaultValue = "0") int page) {
        return users(social.requests(currentUser.require(), page));
    }

    @PostMapping("/requests/{handle}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "acceptFollowRequest")
    public void accept(@PathVariable String handle) {
        social.accept(currentUser.require(), handle);
    }

    @DeleteMapping("/requests/{handle}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "declineFollowRequest")
    public void decline(@PathVariable String handle) {
        social.decline(currentUser.require(), handle);
    }

    @GetMapping("/blocks")
    @Operation(operationId = "listBlockedUsers")
    public List<Responses.SocialUserResponse> blocked(@RequestParam(name = "page", defaultValue = "0") int page) {
        return users(social.blocked(currentUser.require(), page));
    }

    /** Blocks; ends every follow between the two. Idempotent. */
    @PutMapping("/blocks/{handle}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "blockUser")
    public void block(@PathVariable String handle) {
        social.block(currentUser.require(), handle);
    }

    @DeleteMapping("/blocks/{handle}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unblockUser")
    public void unblock(@PathVariable String handle) {
        social.unblock(currentUser.require(), handle);
    }

    /** Reports a user to the moderators (docs/MODERATION.md). */
    @PostMapping("/users/{handle}/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "reportUser")
    public void report(@PathVariable String handle, @Valid @RequestBody Requests.ReportUser request) {
        social.report(currentUser.require(), handle, request.reason(), request.note());
    }

    /**
     * Recommends a title to some of the caller's followers. Only followers:
     * anybody else answers 404. Sending the same title to the same person
     * again while it waits in their list does nothing.
     */
    @PostMapping("/recommendations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "recommendTitle")
    public void recommend(@Valid @RequestBody Requests.Recommend request) {
        social.recommend(currentUser.require(), request.to(), request.titleId(), request.note());
    }

    /** What people have recommended to the caller, newest first, 50 a page. */
    @GetMapping("/recommendations")
    @Operation(operationId = "listRecommendations")
    public List<Responses.RecommendationResponse> recommendations(
            @RequestParam(name = "page", defaultValue = "0") int page) {
        List<SocialService.Received> received = social.recommendations(currentUser.require(), page);
        mapper.prefetchTitles(received.stream().map(SocialService.Received::title).toList());
        return received.stream().map(mapper::toRecommendation).toList();
    }

    /**
     * Marks as seen what the app has shown: everything up to {@code through},
     * the newest id in the list it read, so one that arrived meanwhile keeps
     * its badge. Without it, everything.
     */
    @PostMapping("/recommendations/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "markRecommendationsSeen")
    public void recommendationsSeen(@RequestParam(name = "through", required = false) Long through) {
        social.recommendationsSeen(currentUser.require(), through);
    }

    /** Removes one from the caller's list; idempotent. */
    @DeleteMapping("/recommendations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "dismissRecommendation")
    public void dismiss(@PathVariable long id) {
        social.dismiss(currentUser.require(), id);
    }

    /** Reports a recommendation's sender to the moderators, and removes it from the caller's list. */
    @PostMapping("/recommendations/{id}/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "reportRecommendation")
    public void reportRecommendation(@PathVariable long id, @Valid @RequestBody Requests.ReportUser request) {
        social.reportRecommendation(currentUser.require(), id, request.reason(), request.note());
    }

    private static Responses.OwnSocialProfileResponse own(SocialService.Own own) {
        SocialStore.Profile p = own.profile();
        return new Responses.OwnSocialProfileResponse(p.handle(), p.name(), p.visibility(),
                own.counts().followers(), own.counts().following(), own.pendingRequests(),
                own.guidelinesAccepted(), p.hidden(), p.shareWatching(), own.unseenRecommendations(),
                p.webProfile(), own.unseenLikes());
    }

    private static List<Responses.SocialUserResponse> users(List<SocialService.Entry> entries) {
        return entries.stream().map(SocialController::user).toList();
    }

    private static Responses.SocialUserResponse user(SocialService.Entry e) {
        return new Responses.SocialUserResponse(e.profile().handle(), e.profile().name(),
                e.profile().visibility() != Visibility.EVERYONE, e.following(), e.followsYou(), e.self());
    }
}
