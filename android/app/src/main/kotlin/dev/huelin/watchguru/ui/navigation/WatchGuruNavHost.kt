package dev.huelin.watchguru.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import dev.huelin.watchguru.ui.detail.LinkedTitleScreen
import dev.huelin.watchguru.ui.detail.TitleDetailScreen
import dev.huelin.watchguru.ui.diagnostics.DiagnosticsScreen
import dev.huelin.watchguru.ui.history.HistoryScreen
import dev.huelin.watchguru.ui.imports.ImportScreen
import dev.huelin.watchguru.ui.lists.SharedListScreen
import dev.huelin.watchguru.ui.stats.StatsScreen
import dev.huelin.watchguru.ui.home.HomeScreen
import dev.huelin.watchguru.ui.library.LibraryScreen
import dev.huelin.watchguru.ui.lists.ListDetailScreen
import dev.huelin.watchguru.ui.lists.ListsScreen
import dev.huelin.watchguru.ui.notifications.NotificationSettingsScreen
import dev.huelin.watchguru.ui.server.MediaServerScreen
import dev.huelin.watchguru.ui.profile.ProfileScreen
import dev.huelin.watchguru.ui.profile.ProfileViewModel
import dev.huelin.watchguru.ui.profile.SettingsScreen
import dev.huelin.watchguru.ui.services.MyServicesScreen
import dev.huelin.watchguru.ui.social.EditSocialProfileScreen
import dev.huelin.watchguru.ui.social.FriendsScreen
import dev.huelin.watchguru.ui.social.LikersScreen
import dev.huelin.watchguru.ui.social.LikesScreen
import dev.huelin.watchguru.ui.social.PeopleList
import dev.huelin.watchguru.ui.social.PeopleListScreen
import dev.huelin.watchguru.ui.social.QuizListScreen
import dev.huelin.watchguru.ui.social.QuizScreen
import dev.huelin.watchguru.ui.social.WriteQuizScreen
import dev.huelin.watchguru.ui.social.RecommendationsScreen
import dev.huelin.watchguru.ui.social.UserProfileScreen
import dev.huelin.watchguru.ui.plex.PlexAccountScreen
import dev.huelin.watchguru.ui.trakt.TraktScreen
import dev.huelin.watchguru.ui.search.SearchScreen
import dev.huelin.watchguru.ui.signin.SignInViewModel

/**
 * One nested graph per tab.
 *
 * Every screen belongs to the tab it was reached from. Flat routes left title
 * detail outside every tab, so the bar highlighted nothing on it, and a tab's
 * saved state could hold a sub-screen that reselecting the tab returned to.
 */
@Composable
fun WatchGuruNavHost(
    navController: NavHostController,
    signIn: SignInViewModel,
    onOpenTaste: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The action of the empty screens (#416).
    val openSearch = {
        navController.openTab(TopLevelDestination.SEARCH)
        // The search itself, not a title left open there.
        navController.popBackStack(TopLevelDestination.SEARCH.rootRoute, inclusive = false)
        Unit
    }
    // After an import, and from the end of Up Next (#455).
    val openLibrary = {
        navController.openTab(TopLevelDestination.LIBRARY)
        navController.popBackStack(TopLevelDestination.LIBRARY.rootRoute, inclusive = false)
        Unit
    }
    NavHost(
        navController = navController,
        startDestination = TopLevelDestination.HOME.route,
        modifier = modifier,
        // Material's shared axis within a tab (a list row into its title and
        // back), a quick fade between tabs. Without these Navigation uses a
        // 700ms cross-fade, which read as the app hesitating after a tap.
        // The back swipe keeps Navigation's own look (the screen shrinks under
        // the finger), as in the system's apps: a shared axis has nothing to
        // show for a swipe that is held halfway.
        enterTransition = { if (sameTab()) sharedAxisIn(forward = true) else fadeThroughIn() },
        exitTransition = { if (sameTab()) sharedAxisOut(forward = true) else fadeThroughOut() },
        popEnterTransition = { if (sameTab()) sharedAxisIn(forward = false) else fadeThroughIn() },
        popExitTransition = { if (sameTab()) sharedAxisOut(forward = false) else fadeThroughOut() },
    ) {
        navigation(
            startDestination = TopLevelDestination.HOME.rootRoute,
            route = TopLevelDestination.HOME.route,
        ) {
            composable(
                route = TopLevelDestination.HOME.rootRoute,
                deepLinks = listOf(navDeepLink { uriPattern = Routes.COMING_UP_DEEP_LINK }),
            ) {
                HomeScreen(
                    onOpenTitle = { navController.openTitle(TopLevelDestination.HOME, it) },
                    onOpenSearch = openSearch,
                    onOpenLibrary = openLibrary,
                )
            }
            titleDetail(TopLevelDestination.HOME, navController, deepLinks = listOf(Routes.TITLE_DEEP_LINK, Routes.EPISODE_DEEP_LINK))
        }

        navigation(
            startDestination = TopLevelDestination.SEARCH.rootRoute,
            route = TopLevelDestination.SEARCH.route,
        ) {
            composable(TopLevelDestination.SEARCH.rootRoute) {
                SearchScreen(onOpenTitle = { navController.openTitle(TopLevelDestination.SEARCH, it) })
            }
            composable(
                route = Routes.LINKED_TITLE,
                arguments = listOf(
                    navArgument(Routes.ARG_TITLE_KIND) { type = NavType.StringType },
                    navArgument(Routes.ARG_PROVIDER_ID) { type = NavType.LongType },
                ),
                deepLinks = listOf(
                    navDeepLink { uriPattern = Routes.TITLE_WEB_LINK },
                    navDeepLink { uriPattern = Routes.TITLE_WEB_LINK_SLASH },
                ),
            ) { entry ->
                LinkedTitleScreen(
                    onBack = { navController.closeScreen(entry) },
                    // In its place, so Back does not come through here again.
                    onOpenTitle = { title ->
                        navController.navigate(Routes.titleDetail(TopLevelDestination.SEARCH, title)) {
                            popUpTo(Routes.LINKED_TITLE) { inclusive = true }
                        }
                    },
                )
            }
            titleDetail(TopLevelDestination.SEARCH, navController)
        }

        navigation(
            startDestination = TopLevelDestination.LIBRARY.rootRoute,
            route = TopLevelDestination.LIBRARY.route,
        ) {
            composable(TopLevelDestination.LIBRARY.rootRoute) {
                LibraryScreen(
                    onOpenTitle = { navController.openTitle(TopLevelDestination.LIBRARY, it) },
                    onOpenLists = { navController.navigate(Routes.LISTS) },
                    onOpenSearch = openSearch,
                )
            }
            composable(Routes.LISTS) { entry ->
                ListsScreen(
                    onBack = { navController.closeScreen(entry) },
                    onOpenList = { navController.navigate(Routes.listDetail(it)) },
                )
            }
            composable(
                route = Routes.LIST_DETAIL,
                arguments = listOf(navArgument(Routes.ARG_LIST_ID) { type = NavType.LongType }),
            ) { entry ->
                ListDetailScreen(
                    onBack = { navController.closeScreen(entry) },
                    onOpenSearch = openSearch,
                    onOpenTitle = { navController.openTitle(TopLevelDestination.LIBRARY, TitleId(it)) },
                )
            }
            composable(
                route = Routes.SHARED_LIST,
                arguments = listOf(navArgument(Routes.ARG_SHARE_TOKEN) { type = NavType.StringType }),
                deepLinks = listOf(
                    navDeepLink { uriPattern = Routes.SHARED_LIST_DEEP_LINK },
                    navDeepLink { uriPattern = Routes.SHARED_LIST_WEB_LINK },
                    navDeepLink { uriPattern = Routes.SHARED_LIST_WEB_LINK_SLASH },
                ),
            ) { entry ->
                SharedListScreen(
                    onBack = { navController.closeScreen(entry) },
                    onOpenTitle = { navController.openTitle(TopLevelDestination.LIBRARY, TitleId(it)) },
                )
            }
            titleDetail(TopLevelDestination.LIBRARY, navController)
        }

        navigation(
            startDestination = TopLevelDestination.FRIENDS.rootRoute,
            route = TopLevelDestination.FRIENDS.route,
        ) {
            friendsGraph(navController)
        }

        navigation(
            startDestination = TopLevelDestination.PROFILE.rootRoute,
            route = TopLevelDestination.PROFILE.route,
        ) {
            profileGraph(navController, signIn, onOpenTaste, openSearch, openLibrary)
        }
    }
}

/**
 * Another tab, as the bottom bar opens it: each tab keeps its own stack, and
 * switching does not grow one long back stack across them.
 */
fun NavHostController.openTab(tab: TopLevelDestination) {
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * Back from [entry], if it is still the screen in front.
 *
 * A second tap on the arrow while the screen slides away would otherwise
 * close the one below it too, and from one opened on Home that leaves nothing
 * at all (#480). Asked of the entry rather than of its lifecycle, so that a
 * screen that closes itself when something is saved also does so while the app
 * is in the background.
 */
internal fun NavController.closeScreen(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry?.id == entry.id && popBackStack()

private fun NavHostController.openTitle(tab: TopLevelDestination, titleId: TitleId) {
    navigate(Routes.titleDetail(tab, titleId))
}

private fun NavGraphBuilder.titleDetail(
    tab: TopLevelDestination,
    navController: NavHostController,
    deepLinks: List<String> = emptyList(),
) {
    val openQuiz: (Long) -> Unit = { navController.navigate(Routes.quiz(tab, it)) }
    val writeQuiz: (Long) -> Unit = { navController.navigate(Routes.writeQuiz(tab, it)) }
    val openUser: (String) -> Unit = {
        navController.navigate(
            if (tab == TopLevelDestination.FRIENDS) Routes.socialUser(it) else Routes.titlePerson(tab, it),
        )
    }
    composable(
        route = Routes.titleDetailPattern(tab),
        arguments = listOf(
            navArgument(Routes.ARG_TITLE_ID) { type = NavType.LongType },
            // Only a notification's link names one.
            navArgument(Routes.ARG_EPISODE_ID) {
                type = NavType.LongType
                defaultValue = -1L
            },
        ),
        deepLinks = deepLinks.map { pattern -> navDeepLink { uriPattern = pattern } },
    ) { entry ->
        TitleDetailScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenQuiz = openQuiz,
            onOpenQuizzes = { navController.navigate(Routes.quizList(tab, it)) },
            onWriteQuiz = writeQuiz,
            onOpenUser = openUser,
        )
    }
    // Friends registers its own profile and people routes; every other tab
    // gets copies here, so a person opened from a title stays in that tab.
    if (tab != TopLevelDestination.FRIENDS) {
        composable(
            route = Routes.titlePersonPattern(tab),
            arguments = listOf(navArgument(Routes.ARG_HANDLE) { type = NavType.StringType }),
        ) { entry ->
            UserProfileScreen(
                onBack = { navController.closeScreen(entry) },
                // Only reachable for one's own profile through a followers
                // list; editing it belongs to Friends.
                onEditOwn = { navController.navigate(Routes.SOCIAL_EDIT) },
                onOpenFollowers = { navController.navigate(Routes.titlePeople(tab, PeopleList.FOLLOWERS.route, it)) },
                onOpenFollowing = { navController.navigate(Routes.titlePeople(tab, PeopleList.FOLLOWING.route, it)) },
                onOpenTitle = { navController.openTitle(tab, TitleId(it)) },
            )
        }
        composable(
            route = Routes.titlePeoplePattern(tab),
            arguments = listOf(
                navArgument(Routes.ARG_LIST) { type = NavType.StringType },
                navArgument(Routes.ARG_HANDLE) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            PeopleListScreen(onBack = { navController.closeScreen(entry) }, onOpenUser = openUser)
        }
    }
    composable(
        route = Routes.quizListPattern(tab),
        arguments = listOf(navArgument(Routes.ARG_TITLE_ID) {
            type = NavType.LongType
            defaultValue = -1L
        }),
    ) { entry ->
        QuizListScreen(onBack = { navController.closeScreen(entry) }, onOpenQuiz = openQuiz, onWriteQuiz = writeQuiz)
    }
    composable(
        route = Routes.quizPattern(tab),
        arguments = listOf(navArgument(Routes.ARG_QUIZ_ID) { type = NavType.LongType }),
    ) { entry ->
        QuizScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenTitle = { navController.openTitle(tab, TitleId(it)) },
            onEdit = { navController.navigate(Routes.editQuiz(tab, it)) },
        )
    }
    composable(
        route = Routes.editQuizPattern(tab),
        arguments = listOf(navArgument(Routes.ARG_QUIZ_ID) { type = NavType.LongType }),
    ) { entry ->
        // Back to the quiz it came from, which loads it again.
        WriteQuizScreen(onBack = { navController.closeScreen(entry) }, onSaved = { navController.closeScreen(entry) })
    }
    composable(
        route = Routes.writeQuizPattern(tab),
        arguments = listOf(navArgument(Routes.ARG_TITLE_ID) { type = NavType.LongType }),
    ) { entry ->
        WriteQuizScreen(
            onBack = { navController.closeScreen(entry) },
            // The quiz in place of the editor, so Back from it does not
            // return to a form that has already been sent.
            onSaved = { id ->
                navController.navigate(Routes.quiz(tab, id)) {
                    popUpTo(Routes.writeQuizPattern(tab)) { inclusive = true }
                }
            },
        )
    }
}

private fun NavGraphBuilder.friendsGraph(navController: NavHostController) {
    val openUser: (String) -> Unit = { navController.navigate(Routes.socialUser(it)) }
    val openFollowers: (String) -> Unit = { navController.navigate(Routes.socialPeople(PeopleList.FOLLOWERS.route, it)) }
    val openFollowing: (String) -> Unit = { navController.navigate(Routes.socialPeople(PeopleList.FOLLOWING.route, it)) }
    val openTitle: (Long) -> Unit = { navController.openTitle(TopLevelDestination.FRIENDS, TitleId(it)) }
    titleDetail(TopLevelDestination.FRIENDS, navController)
    composable(TopLevelDestination.FRIENDS.rootRoute) {
        FriendsScreen(
            onEditProfile = { navController.navigate(Routes.SOCIAL_EDIT) },
            onOpenUser = openUser,
            onOpenFollowers = openFollowers,
            onOpenFollowing = openFollowing,
            onOpenRequests = { navController.navigate(Routes.socialPeople(PeopleList.REQUESTS.route)) },
            onOpenBlocked = { navController.navigate(Routes.socialPeople(PeopleList.BLOCKED.route)) },
            onOpenTitle = openTitle,
            onOpenRecommendations = { navController.navigate(Routes.SOCIAL_RECOMMENDATIONS) },
            onOpenLikes = { navController.navigate(Routes.SOCIAL_LIKES) },
            onOpenQuizzes = { navController.navigate(Routes.quizList(TopLevelDestination.FRIENDS)) },
        )
    }
    composable(Routes.SOCIAL_RECOMMENDATIONS) { entry ->
        RecommendationsScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenTitle = openTitle,
            onOpenUser = openUser,
        )
    }
    composable(Routes.SOCIAL_LIKES) { entry ->
        LikesScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenTitle = openTitle,
            onOpenUser = openUser,
        )
    }
    composable(
        route = Routes.SOCIAL_LIKERS,
        arguments = listOf(navArgument(Routes.ARG_VIEWING_ID) { type = NavType.LongType }),
    ) { entry ->
        LikersScreen(onBack = { navController.closeScreen(entry) }, onOpenUser = openUser)
    }
    composable(Routes.SOCIAL_EDIT) { entry ->
        EditSocialProfileScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(
        route = Routes.SOCIAL_USER,
        arguments = listOf(navArgument(Routes.ARG_HANDLE) { type = NavType.StringType }),
        deepLinks = listOf(navDeepLink { uriPattern = Routes.SOCIAL_USER_DEEP_LINK }),
    ) { entry ->
        UserProfileScreen(
            onBack = { navController.closeScreen(entry) },
            onEditOwn = { navController.navigate(Routes.SOCIAL_EDIT) },
            onOpenFollowers = openFollowers,
            onOpenFollowing = openFollowing,
            onOpenTitle = openTitle,
            onOpenLikers = { navController.navigate(Routes.socialLikers(it)) },
        )
    }
    composable(
        route = Routes.SOCIAL_PEOPLE,
        arguments = listOf(
            navArgument(Routes.ARG_LIST) { type = NavType.StringType },
            navArgument(Routes.ARG_HANDLE) {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
        ),
    ) { entry ->
        PeopleListScreen(onBack = { navController.closeScreen(entry) }, onOpenUser = openUser)
    }
}

private fun NavGraphBuilder.profileGraph(
    navController: NavHostController,
    signIn: SignInViewModel,
    onOpenTaste: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    composable(TopLevelDestination.PROFILE.rootRoute) {
        ProfileScreen(
            onOpenHistory = { navController.navigate(Routes.HISTORY) },
            onOpenStats = { navController.navigate(Routes.STATS) },
            onOpenSettings = { navController.navigate(Routes.SETTINGS) },
            onOpenTitle = { navController.openTitle(TopLevelDestination.PROFILE, TitleId(it)) },
            onOpenTaste = onOpenTaste,
            onOpenLibrary = onOpenLibrary,
            onEditFriendsProfile = { navController.navigate(Routes.PROFILE_SOCIAL_EDIT) },
        )
    }
    composable(Routes.PROFILE_SOCIAL_EDIT) { entry ->
        EditSocialProfileScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(Routes.SETTINGS) { entry ->
        // The profile's own view model, so a region or name changed here is
        // on the profile on the way back without loading it again.
        val profileEntry = remember(entry) {
            navController.getBackStackEntry(TopLevelDestination.PROFILE.rootRoute)
        }
        SettingsScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenServer = { navController.navigate(Routes.mediaServer(it)) },
            onOpenTrakt = { navController.navigate(Routes.TRAKT) },
            onOpenPlex = { navController.navigate(Routes.PLEX_ACCOUNT) },
            onOpenImport = { navController.navigate(Routes.IMPORT) },
            onOpenNotifications = { navController.navigate(Routes.NOTIFICATIONS) },
            onOpenMyServices = { navController.navigate(Routes.MY_SERVICES) },
            onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
            signIn = signIn,
            viewModel = hiltViewModel<ProfileViewModel>(profileEntry),
        )
    }
    titleDetail(TopLevelDestination.PROFILE, navController)
    composable(Routes.HISTORY) { entry ->
        HistoryScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenSearch = onOpenSearch,
            onOpenLibrary = onOpenLibrary,
        )
    }
    composable(Routes.STATS) { entry ->
        StatsScreen(
            onBack = { navController.closeScreen(entry) },
            onOpenSearch = onOpenSearch,
            onOpenLibrary = onOpenLibrary,
        )
    }
    composable(
        route = Routes.MEDIA_SERVER,
        arguments = listOf(navArgument(Routes.ARG_SERVICE) { type = NavType.StringType }),
    ) { entry ->
        MediaServerScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(Routes.TRAKT) { entry ->
        TraktScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(Routes.PLEX_ACCOUNT) { entry ->
        PlexAccountScreen(
            onBack = { navController.closeScreen(entry) },
            onUseWebhook = { navController.navigate(Routes.mediaServer("plex")) },
        )
    }
    composable(Routes.IMPORT) { entry ->
        ImportScreen(
            onBack = { navController.closeScreen(entry) },
            onSeeLibrary = {
                // Not left behind on Profile, where the finished import would
                // still be on screen on the way back.
                if (navController.closeScreen(entry)) onOpenLibrary()
            },
        )
    }
    composable(Routes.NOTIFICATIONS) { entry ->
        NotificationSettingsScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(Routes.MY_SERVICES) { entry ->
        MyServicesScreen(onBack = { navController.closeScreen(entry) })
    }
    composable(Routes.DIAGNOSTICS) { entry ->
        DiagnosticsScreen(onBack = { navController.closeScreen(entry) })
    }
}

private const val MOTION_MS = 300

/** Both screens belong to the same tab's graph: a push or pop, not a tab switch. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.sameTab(): Boolean =
    initialState.destination.parent?.route == targetState.destination.parent?.route

// Material 3's shared X axis: the old screen fades out over the first 90ms,
// the new one comes in a tenth of the width from the side it is heading from
// and fades in over the rest. The full-width iOS slide is too much travel.
private const val FADE_OUT_MS = 90
private const val FADE_IN_MS = MOTION_MS - FADE_OUT_MS

private fun sharedAxisIn(forward: Boolean): EnterTransition =
    slideInHorizontally(tween(MOTION_MS)) { width -> if (forward) width / 10 else -width / 10 } +
        fadeIn(tween(FADE_IN_MS, delayMillis = FADE_OUT_MS))

private fun sharedAxisOut(forward: Boolean): ExitTransition =
    slideOutHorizontally(tween(MOTION_MS)) { width -> if (forward) -width / 10 else width / 10 } +
        fadeOut(tween(FADE_OUT_MS))

// Material 3's fade through, between tabs: out in 90ms, then in over 210ms
// while growing from 92%.
private fun fadeThroughIn(): EnterTransition =
    fadeIn(tween(FADE_IN_MS, delayMillis = FADE_OUT_MS)) +
        scaleIn(tween(FADE_IN_MS, delayMillis = FADE_OUT_MS), initialScale = 0.92f)

private fun fadeThroughOut(): ExitTransition = fadeOut(tween(FADE_OUT_MS))
