package dev.huelin.watchguru.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.util.Consumer
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.huelin.watchguru.BuildConfig
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ads.AdBanner
import dev.huelin.watchguru.ads.AdsViewModel
import dev.huelin.watchguru.analytics.AnalyticsViewModel
import dev.huelin.watchguru.isAppLink
import dev.huelin.watchguru.ui.navigation.TopLevelDestination
import dev.huelin.watchguru.ui.navigation.WatchGuruNavHost
import dev.huelin.watchguru.ui.navigation.openTab
import dev.huelin.watchguru.ui.signin.AuthState
import dev.huelin.watchguru.ui.social.FriendsBadgeViewModel
import dev.huelin.watchguru.ui.signin.EmailSignInDialog
import dev.huelin.watchguru.ui.signin.SignInScreen
import dev.huelin.watchguru.ui.signin.SignInViewModel
import dev.huelin.watchguru.ui.sync.OnNetworkReturn
import dev.huelin.watchguru.ui.sync.SyncViewModel
import dev.huelin.watchguru.ui.taste.TasteSetupOverlay
import dev.huelin.watchguru.ui.taste.TasteViewModel
import dev.huelin.watchguru.ui.theme.WatchGuruTheme
import kotlinx.coroutines.flow.first

/**
 * The whole app, gated on having a token.
 *
 * [SignInViewModel] is resolved here rather than inside the nav graph so that
 * it is scoped to the Activity: the navigation host and the profile screen act
 * on one instance, not one per destination.
 */
@Composable
fun WatchGuruApp() {
    val signIn: SignInViewModel = hiltViewModel()
    val authState by signIn.state.collectAsStateWithLifecycle()
    val appleSigningIn by signIn.appleSigningIn.collectAsStateWithLifecycle()
    val emailSignIn by signIn.emailSignIn.collectAsStateWithLifecycle()
    val emailSignInAvailable by signIn.emailSignInAvailable.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // A link that arrived on the way in, kept until there is somebody to open
    // it for (#572); saved, since Google's and Apple's pages can turn or end
    // this one. The link the app was started with needs no keeping: the
    // navigation reads it from the activity's own intent.
    var waitingLink by rememberSaveable { mutableStateOf<Uri?>(null) }
    if (authState != AuthState.SignedIn) {
        OnNewIntent { intent -> intent.data?.takeIf(::isAppLink)?.let { waitingLink = it } }
    }

    when (val state = authState) {
        // The stored-token check is synchronous, so this is a single frame at
        // most. It exists so the sign-in screen never flashes for a user who is
        // already signed in.
        AuthState.Checking -> Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        AuthState.SignedIn -> SignedInScaffold(signIn, waitingLink, onLinkOpened = { waitingLink = null })

        else -> SignInScreen(
            state = state,
            // Credential Manager presents a bottom sheet, so it needs the
            // Activity rather than the application context.
            onSignIn = { signIn.signInWithGoogle(context.findActivity()) },
            onSignInWithApple = if (BuildConfig.APPLE_SIGN_IN) {
                { signIn.signInWithApple(context.findActivity()) }
            } else {
                null
            },
            appleSigningIn = appleSigningIn,
            // Only once the backend can mail the codes (#213).
            onSignInWithEmail = if (emailSignInAvailable) signIn::openEmailSignIn else null,
        )
    }

    // Over the welcome, until it signs in or is closed (#213).
    emailSignIn?.let { flow ->
        if (authState != AuthState.SignedIn) {
            WatchGuruTheme(darkTheme = true, dynamicColor = false) {
                EmailSignInDialog(flow = flow, onClose = signIn::closeEmailSignIn)
            }
        }
    }
}

/**
 * The Activity behind a Compose [Context].
 *
 * `LocalContext` is not always the Activity itself -- Compose and Material
 * hand back a [ContextWrapper] in several situations -- so a direct cast is
 * not safe.
 */
internal tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error("Expected an Activity context, got ${this::class.java.name}")
}

/** What reaches the activity while it runs, which is singleTop, as long as this is shown. */
@Composable
private fun OnNewIntent(onIntent: (Intent) -> Unit) {
    val context = LocalContext.current
    val current by rememberUpdatedState(onIntent)
    DisposableEffect(context) {
        val activity = context.findActivity() as? ComponentActivity
        val listener = Consumer<Intent> { current(it) }
        activity?.addOnNewIntentListener(listener)
        onDispose { activity?.removeOnNewIntentListener(listener) }
    }
}

@Composable
private fun SignedInScaffold(signIn: SignInViewModel, waitingLink: Uri?, onLinkOpened: () -> Unit) {
    val sync: SyncViewModel = hiltViewModel()
    val pending by sync.pending.collectAsStateWithLifecycle()
    val lost by sync.lost.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val ads: AdsViewModel = hiltViewModel()
    val adsState by ads.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // The number on the Friends tab: requests and recommendations waiting.
    val friendsBadge: FriendsBadgeViewModel = hiltViewModel()
    val friendsWaiting by friendsBadge.count.collectAsStateWithLifecycle()

    // On every return to the foreground, not on a timer: the moment worth
    // trying is when the user picks the phone up, which is also when the signal
    // is most likely to have come back.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                sync.syncNow()
                friendsBadge.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // And when the connection comes back with the app still open (#412).
    OnNetworkReturn(sync::syncNow)

    // The swipe taste setup (#120): a new account sees it once after
    // signing in, asked of the server so it is once per account rather than
    // once per install. Drawn over everything, the tabs included.
    val taste: TasteViewModel = hiltViewModel()
    val tasteOpen by taste.open.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { taste.checkOnboarding() }

    // Consent is asked here, once signed in, rather than at launch: a consent
    // form in front of the sign-in screen would be the first thing a new user
    // ever sees of the app. And after the taste setup, not over it (#418):
    // the app shows something of itself before it asks. The status alone is
    // read at once, without a form. Only the first call in a process does
    // anything.
    val tasteChecked by taste.checked.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { ads.prepare(context.findActivity()) }
    LaunchedEffect(tasteChecked, tasteOpen) {
        // Read now, not as they were when this was drawn: the next person to
        // sign in is looked up from the start.
        if (taste.checked.value && !taste.open.value) ads.gather(context.findActivity())
    }

    val navController = rememberNavController()
    // NEW_TASK and CLEAR_TASK together (widgets send NEW_TASK, #281):
    // Navigation then rebuilds the stack in place as Home and the link's
    // screen, so Back returns to Home. NEW_TASK alone restarts the activity, a
    // visible flash.
    fun open(link: Intent) {
        link.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        navController.handleDeepLink(link)
    }
    // A watchguru:// link (a shared list, #295) arriving while the app runs
    // comes here instead of starting a second copy.
    OnNewIntent { open(Intent(it)) }
    // And the one that arrived on the sign-in screen (#572), once the
    // screens it leads to are there: before that it could not be opened.
    LaunchedEffect(waitingLink) {
        if (waitingLink != null) {
            navController.currentBackStackEntryFlow.first()
            open(Intent(Intent.ACTION_VIEW, waitingLink))
            onLinkOpened()
        }
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    // One screen_view per screen opened: keyed on the back stack entry, so
    // recomposing does not repeat it. Named from the route pattern, so no id
    // from the filled-in route ever reaches Analytics.
    val analytics: AnalyticsViewModel = hiltViewModel()
    LaunchedEffect(backStackEntry?.id) { analytics.screen(currentDestination?.route) }

    // Reselecting the tab you are on goes to its root. Restoring saved state
    // here would return to whatever sub-screen was last open, which is the
    // opposite of what the tap asks for.
    fun select(destination: TopLevelDestination, selected: Boolean) {
        if (selected) {
            navController.popBackStack(destination.rootRoute, inclusive = false)
        } else {
            navController.openTab(destination)
        }
    }
    // Works for sub-screens too, because each one sits in its tab's nested
    // graph: title detail opened from Library is under "library" in the
    // hierarchy.
    fun selected(destination: TopLevelDestination) =
        currentDestination?.hierarchy?.any { it.route == destination.route } == true

    // Tablets and unfolded phones, and a phone on its side, where the bottom
    // bar would take a fifth of the height.
    val rail = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp
    val edges = WindowInsets.systemBars.union(WindowInsets.displayCutout)

    Box(Modifier.fillMaxSize()) {
        // Hidden from TalkBack while the taste setup covers it, so focus
        // cannot wander into the tabs underneath.
        Row(if (tasteOpen) Modifier.clearAndSetSemantics {} else Modifier) {
            if (rail) {
                NavigationRail(windowInsets = edges.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)) {
                    // Scrolls when a phone on its side is too low for five
                    // tabs, which large text makes of most.
                    Column(
                        // A group of its own: TalkBack counts the tabs in the
                        // group right above them ("2 of 5").
                        modifier = Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TopLevelDestination.entries.forEach { destination ->
                            val selected = selected(destination)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { select(destination, selected) },
                                icon = { DestinationIcon(destination, friendsWaiting) },
                                label = { DestinationLabel(destination) },
                            )
                        }
                    }
                }
            }
            Scaffold(
                modifier = Modifier
                    .weight(1f)
                    // The rail has cleared the edge on its side.
                    .then(if (rail) Modifier.consumeWindowInsets(edges.only(WindowInsetsSides.Start)) else Modifier),
                // No insets of its own. Every screen inside draws its own top bar, and
                // that bar already pads for the status bar; when this outer Scaffold
                // padded for it too, every screen opened with about 100dp of blank
                // space above its title. The bottom is covered by the NavigationBar,
                // which pads for the gesture area itself, or beside a rail by the
                // screens.
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    Column {
                        // Above the navigation bar, so the bar stays where thumbs expect
                        // it and keeps handling the gesture inset itself.
                        // Not while the taste setup covers the screen: an ad that is
                        // loaded and counted but cannot be seen breaks AdMob's rules.
                        if (!tasteOpen) {
                            AdBanner(canShowAds = adsState.canShowAds, atBottomEdge = rail)
                        }
                        if (!rail) {
                            NavigationBar {
                                TopLevelDestination.entries.forEach { destination ->
                                    val selected = selected(destination)
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { select(destination, selected) },
                                        icon = { DestinationIcon(destination, friendsWaiting) },
                                        label = { DestinationLabel(destination) },
                                    )
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                Column(
                    modifier = Modifier
                        .padding(padding)
                        // Tells the inner Scaffolds the bottom bar has already taken
                        // the bottom inset, so they do not pad for it a second time.
                        .consumeWindowInsets(padding),
                ) {
                    // Only when there is something to say. A permanent "synced" badge
                    // is noise; "3 changes waiting" is information, and it is the
                    // honest answer to "did my taps on the train count?".
                    if (lost > 0) {
                        LostChangesBanner(count = lost, onDismiss = sync::lostShown)
                    }
                    if (pending > 0) {
                        // Whichever banner is on top clears the status bar.
                        PendingChangesBanner(count = pending, top = lost == 0)
                    }
                    WatchGuruNavHost(
                        navController = navController,
                        signIn = signIn,
                        onOpenTaste = taste::openFromProfile,
                        // With a banner on top it has already cleared the status bar,
                        // so the screen below must not clear it again.
                        modifier = if (pending > 0 || lost > 0) {
                            Modifier.consumeWindowInsets(WindowInsets.statusBars)
                        } else {
                            Modifier
                        },
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = tasteOpen,
            enter = fadeIn() + slideInVertically { it / 8 },
            exit = fadeOut() + slideOutVertically { it / 8 },
        ) {
            TasteSetupOverlay(viewModel = taste)
        }
    }
}

/** Clear of a camera cutout or system buttons at the side, on a phone held sideways. */
@Composable
private fun Modifier.sidesPadding(): Modifier =
    windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))

/**
 * A tab's name on one line. Large text makes it larger only as far as a fifth
 * of the screen allows: names are single words, which broke in the middle.
 */
@Composable
private fun DestinationLabel(destination: TopLevelDestination) {
    val density = LocalDensity.current
    val color = LocalContentColor.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)),
    ) {
        BasicText(
            text = stringResource(destination.label),
            style = LocalTextStyle.current,
            color = { color },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.25.sp),
        )
    }
}

/** A tab's icon; on Friends with how many requests and recommendations wait. */
@Composable
private fun DestinationIcon(destination: TopLevelDestination, friendsWaiting: Int) {
    if (destination == TopLevelDestination.FRIENDS && friendsWaiting > 0) {
        val waiting = pluralStringResource(R.plurals.social_waiting, friendsWaiting, friendsWaiting)
        BadgedBox(
            badge = {
                Badge(Modifier.semantics { contentDescription = waiting }) {
                    Text(if (friendsWaiting > 99) "99+" else friendsWaiting.toString())
                }
            },
        ) {
            Icon(destination.icon, contentDescription = null)
        }
    } else {
        Icon(destination.icon, contentDescription = null)
    }
}

/**
 * "Some of what you did is not on the server yet."
 *
 * Deliberately not an error. Nothing has gone wrong: the changes are stored and
 * will be sent. It exists so a user who marked three episodes underground can
 * see that the app knows about them.
 */
@Composable
private fun PendingChangesBanner(count: Int, top: Boolean) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = pluralStringResource(R.plurals.pending_changes, count, count),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                // The banner at the top of the screen is the one that clears
                // the status bar.
                .then(if (top) Modifier.statusBarsPadding() else Modifier)
                .sidesPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * "Some of what you did will not happen."
 *
 * The other banner's opposite, and rare: the server refused a change that
 * waited, or kept failing on it for a day. It is an error, it is said aloud
 * once, and it stays until the person has seen it: a message that left by
 * itself after a few seconds would mostly be shown to nobody, since the queue
 * is usually sent as the app opens.
 */
@Composable
private fun LostChangesBanner(count: Int, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .statusBarsPadding()
                .sidesPadding()
                .padding(start = 16.dp, end = 4.dp),
        ) {
            Text(
                text = pluralStringResource(R.plurals.lost_changes, count, count),
                // Not the small print of the line below it: this one says
                // something was lost.
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = onDismiss,
                // The button's own colour is the theme's primary, which is not
                // chosen to be read on an error container.
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Text(stringResource(R.string.action_ok))
            }
        }
    }
}
