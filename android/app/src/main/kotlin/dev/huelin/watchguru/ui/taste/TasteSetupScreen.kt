package dev.huelin.watchguru.ui.taste

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil.compose.AsyncImage
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.TasteCard
import dev.huelin.watchguru.api.models.TastePreferences
import dev.huelin.watchguru.ui.components.scoreText
import dev.huelin.watchguru.ui.components.ErrorView
import dev.huelin.watchguru.ui.components.Poster
import dev.huelin.watchguru.ui.components.SelectionMark
import dev.huelin.watchguru.ui.detail.TitleDetailScreen
import dev.huelin.watchguru.ui.imports.BringHistoryDialog
import dev.huelin.watchguru.ui.navigation.Routes
import dev.huelin.watchguru.ui.navigation.closeScreen
import dev.huelin.watchguru.ui.theme.caution
import dev.huelin.watchguru.ui.theme.positive
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The stamps sit on poster artwork, the same in either theme. Everything on
// the screen's own background uses the theme's positive and caution, which
// pass AA as text.
private val StampSeenColor = Color(0xFF2E9E62) // a11y: artwork
private val StampNopeColor = Color(0xFFE0712C) // a11y: artwork

/** The summary's margin at the sides; its row of posters runs over it. */
private val SummaryMargin = 24.dp

/**
 * The full-screen taste setup (#120): welcome, quick picks, the swipe deck
 * and a summary, drawn over the whole app.
 *
 * Its own small navigation host, so a card's details open the app's real title
 * screen (which reads its id from its back stack entry) and Back returns to the
 * deck rather than leaving the setup.
 */
@Composable
fun TasteSetupOverlay(viewModel: TasteViewModel) {
    val nav = rememberNavController()
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        NavHost(navController = nav, startDestination = "taste/steps") {
            composable("taste/steps") {
                TasteSteps(viewModel = viewModel, onOpenTitle = { details ->
                    nav.navigate("taste/title/${details.titleId}?card=${details.cardKey}") { launchSingleTop = true }
                })
            }
            composable(
                route = "taste/title/{${Routes.ARG_TITLE_ID}}?card={card}",
                arguments = listOf(
                    navArgument(Routes.ARG_TITLE_ID) { type = NavType.LongType },
                    navArgument("card") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val cardKey = entry.arguments?.getString("card").orEmpty()
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        TitleDetailScreen(onBack = { nav.closeScreen(entry) })
                    }
                    DetailsDecisionBar(onDecide = { verdict ->
                        // The card these details were opened for, and only if
                        // it is still on top.
                        viewModel.swipe(verdict, cardKey)
                        nav.closeScreen(entry)
                    })
                }
            }
        }
    }
}

@Composable
private fun TasteSteps(viewModel: TasteViewModel, onOpenTitle: (TasteViewModel.OpenDetails) -> Unit) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val details by viewModel.details.collectAsStateWithLifecycle()

    LaunchedEffect(details) {
        details?.let {
            viewModel.detailsShown()
            onOpenTitle(it)
        }
    }

    BackHandler {
        when (step) {
            TasteStep.WELCOME -> viewModel.close(skipped = true)
            TasteStep.PICKS -> if (viewModel.startsAtPicks) viewModel.close(skipped = false) else viewModel.goTo(TasteStep.WELCOME)
            TasteStep.DECK -> viewModel.goTo(TasteStep.PICKS)
            TasteStep.SUMMARY -> viewModel.close(skipped = false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            when (step) {
                TasteStep.WELCOME -> WelcomeStep(viewModel)
                TasteStep.PICKS -> PicksStep(viewModel)
                TasteStep.DECK -> DeckStep(viewModel)
                TasteStep.SUMMARY -> SummaryStep(viewModel)
            }
        }
    }
}

// ---------- Welcome ----------

@Composable
private fun WelcomeStep(viewModel: TasteViewModel) {
    val cards by viewModel.cards.collectAsStateWithLifecycle()
    var bringingHistory by rememberSaveable { mutableStateOf(false) }
    if (bringingHistory) {
        BringHistoryDialog(onDismiss = { bringingHistory = false })
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { viewModel.close(skipped = true) }) {
                Text(stringResource(R.string.taste_skip_setup))
            }
        }
        // Scrolls at large font sizes, so "Get started" is never pushed off
        // the screen.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Box(
            modifier = Modifier.fillMaxWidth().height(290.dp),
            contentAlignment = Alignment.Center,
        ) {
            FanPoster(cards.getOrNull(1), Modifier.offset(x = (-80).dp, y = 20.dp).rotate(-10f))
            FanPoster(cards.getOrNull(2), Modifier.offset(x = 80.dp, y = 20.dp).rotate(10f))
            FanPoster(cards.getOrNull(0), Modifier.graphicsLayer(scaleX = 1.15f, scaleY = 1.15f))
        }
        Text(
            stringResource(R.string.taste_welcome_title),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 24.dp),
        )
        Text(
            stringResource(R.string.taste_welcome_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GestureHint(Icons.Outlined.Check, MaterialTheme.colorScheme.positive, stringResource(R.string.taste_seen_it), Modifier.weight(1f))
            GestureHint(Icons.Outlined.ArrowUpward, MaterialTheme.colorScheme.primary, stringResource(R.string.taste_want_it), Modifier.weight(1f))
            GestureHint(Icons.Outlined.Close, MaterialTheme.colorScheme.caution, stringResource(R.string.taste_not_interested), Modifier.weight(1f))
        }
        }
        Button(
            onClick = { viewModel.goTo(TasteStep.PICKS) },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp),
        ) {
            Text(stringResource(R.string.taste_get_started))
        }
        // Somebody switching apps (#254) brings their history first, so the
        // deck does not ask about titles they already logged. Right under the
        // primary action, as the secondary choice, not fine print.
        TextButton(
            onClick = { bringingHistory = true },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.bring_history_entry), textAlign = TextAlign.Center)
        }
        Text(
            stringResource(R.string.taste_welcome_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun FanPoster(card: TasteCard?, modifier: Modifier) {
    Box(
        modifier = modifier
            .width(150.dp)
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (card?.posterUrl != null) {
            AsyncImage(
                model = card.posterUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun GestureHint(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, text: String, modifier: Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 6.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

// ---------- Quick picks ----------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PicksStep(viewModel: TasteViewModel) {
    val kinds by viewModel.kinds.collectAsStateWithLifecycle()
    val genres by viewModel.genres.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!viewModel.startsAtPicks) {
                IconButton(onClick = { viewModel.goTo(TasteStep.WELCOME) }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                }
            } else {
                IconButton(onClick = { viewModel.close(skipped = false) }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.taste_close))
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { viewModel.savePicksAndStart() }) { Text(stringResource(R.string.taste_no_preference)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.taste_picks_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                stringResource(R.string.taste_picks_body),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            val kindOptions = listOf(
                TastePreferences.Kinds.SERIES to R.string.taste_kind_series,
                TastePreferences.Kinds.MOVIES to R.string.taste_kind_movies,
                TastePreferences.Kinds.BOTH to R.string.taste_kind_both,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
                kindOptions.forEachIndexed { index, (kind, label) ->
                    SegmentedButton(
                        selected = kind == kinds,
                        onClick = { viewModel.setKinds(kind) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = kindOptions.size),
                        label = { Text(stringResource(label), maxLines = 1) },
                    )
                }
            }
            Text(
                stringResource(R.string.taste_genres_you_like).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 26.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                TasteGenres.order.forEach { genre ->
                    FilterChip(
                        selected = genre in genres,
                        onClick = { viewModel.toggleGenre(genre) },
                        label = { Text(stringResource(TasteGenres.label(genre.value))) },
                        modifier = Modifier.heightIn(min = 40.dp),
                    )
                }
            }
        }
        Button(
            onClick = { viewModel.savePicksAndStart() },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp).heightIn(min = 52.dp),
        ) {
            Text(stringResource(R.string.taste_start_swiping))
        }
    }
}

/** The quick-pick genres, most common first, and their names. */
object TasteGenres {
    val order = listOf(
        TastePreferences.Genres.CRIME, TastePreferences.Genres.SCIFI, TastePreferences.Genres.COMEDY,
        TastePreferences.Genres.DRAMA, TastePreferences.Genres.THRILLER, TastePreferences.Genres.FANTASY,
        TastePreferences.Genres.ANIMATION, TastePreferences.Genres.DOCUMENTARY, TastePreferences.Genres.ROMANCE,
        TastePreferences.Genres.HORROR, TastePreferences.Genres.ACTION, TastePreferences.Genres.REALITY,
        TastePreferences.Genres.MYSTERY, TastePreferences.Genres.FAMILY, TastePreferences.Genres.HISTORY,
    )

    fun label(key: String): Int = when (key) {
        "ACTION" -> R.string.taste_genre_action
        "ANIMATION" -> R.string.taste_genre_animation
        "COMEDY" -> R.string.taste_genre_comedy
        "CRIME" -> R.string.taste_genre_crime
        "DOCUMENTARY" -> R.string.taste_genre_documentary
        "DRAMA" -> R.string.taste_genre_drama
        "FAMILY" -> R.string.taste_genre_family
        "FANTASY" -> R.string.taste_genre_fantasy
        "HISTORY" -> R.string.taste_genre_history
        "HORROR" -> R.string.taste_genre_horror
        "MYSTERY" -> R.string.taste_genre_mystery
        "REALITY" -> R.string.taste_genre_reality
        "ROMANCE" -> R.string.taste_genre_romance
        "SCIFI" -> R.string.taste_genre_scifi
        else -> R.string.taste_genre_thriller
    }
}

// ---------- Deck ----------

/** How far a card travels, in dp, before letting go counts as a swipe. Same as iOS. */
private const val THRESHOLD_DP = 110
/** How far ahead a fling is projected, in seconds: a quick flick counts. */
private const val FLING_PROJECTION = 0.15f

@Composable
private fun DeckStep(viewModel: TasteViewModel) {
    val cards by viewModel.cards.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val lastAction by viewModel.lastAction.collectAsStateWithLifecycle()
    val canMarkStillWatching by viewModel.canMarkStillWatching.collectAsStateWithLifecycle()
    val unsaved by viewModel.unsaved.collectAsStateWithLifecycle()
    val openingDetails by viewModel.openingDetails.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val threshold = with(LocalDensity.current) { THRESHOLD_DP.dp.toPx() }
    val reduceMotion = rememberReduceMotion()

    val top = cards.firstOrNull()
    // Keyed by type and id: a film and a series can share a TMDB id.
    val topKey = top?.let(viewModel::key)
    var dragX by remember(topKey) { mutableFloatStateOf(0f) }
    var dragY by remember(topKey) { mutableFloatStateOf(0f) }
    var leaving by remember { mutableStateOf<TasteVerdict?>(null) }
    var armed by remember(topKey) { mutableStateOf<TasteVerdict?>(null) }
    val velocity = remember(topKey) { VelocityTracker() }
    // The spring back after a short drag: cancelled when the card is grabbed
    // again or sent off, or it would overwrite the finger's movement.
    var settle by remember(topKey) { mutableStateOf<Job?>(null) }
    val view = LocalView.current
    val announcements = mapOf(
        TasteVerdict.SEEN to stringResource(R.string.taste_feedback_seen),
        TasteVerdict.WANT to stringResource(R.string.taste_feedback_want),
        TasteVerdict.NOT_INTERESTED to stringResource(R.string.taste_feedback_not_interested),
        TasteVerdict.SKIP to stringResource(R.string.taste_feedback_skipped),
    )
    // "Don't know" fades the card instead of throwing it; the next card
    // fades in the same way, which also covers a card brought back by undo.
    val cardAlpha by animateFloatAsState(if (leaving == TasteVerdict.SKIP) 0f else 1f, label = "card alpha")

    fun verdictFor(x: Float, y: Float): TasteVerdict? = when {
        x > threshold -> TasteVerdict.SEEN
        x < -threshold -> TasteVerdict.NOT_INTERESTED
        y < -threshold && abs(x) < threshold -> TasteVerdict.WANT
        else -> null
    }

    fun decide(verdict: TasteVerdict) {
        val card = top ?: return
        if (leaving != null) return
        settle?.cancel()
        leaving = verdict
        val key = viewModel.key(card)
        scope.launch {
            val (tx, ty) = when (verdict) {
                TasteVerdict.SEEN -> 2000f to dragY
                TasteVerdict.NOT_INTERESTED -> -2000f to dragY
                TasteVerdict.WANT -> dragX to -3000f
                TasteVerdict.SKIP -> dragX to dragY + threshold
            }
            if (reduceMotion) {
                delay(120)
            } else {
                coroutineScope {
                    launch { animate(dragX, tx, animationSpec = tween(220)) { value, _ -> dragX = value } }
                    animate(dragY, ty, animationSpec = tween(220)) { value, _ -> dragY = value }
                }
            }
            // Said out loud each time: a live region only speaks when its
            // text changes, so two "seen" in a row would be announced once.
            @Suppress("DEPRECATION") // Still the only one-shot announcement for a View-less moment like this.
            if (viewModel.swipe(verdict, key)) view.announceForAccessibility(announcements.getValue(verdict))
            leaving = null
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
        // Header: undo, progress, done.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Not while a card is flying out: its verdict would land on the
            // card the undo brings back.
            FilledTonalIconButton(onClick = viewModel::undo, enabled = history.isNotEmpty() && leaving == null) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.taste_undo))
            }
            Text(
                stringResource(R.string.taste_progress, history.size, viewModel.suggested),
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = viewModel::showSummary) { Text(stringResource(R.string.taste_done)) }
        }
        LinearProgressIndicator(
            progress = { (history.size.coerceAtMost(viewModel.suggested)).toFloat() / viewModel.suggested },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        // What has been learned so far.
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.taste_learning).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val learned = profile?.topGenres.orEmpty().take(3)
            if (learned.isEmpty()) {
                Text(
                    stringResource(R.string.taste_swipe_to_start),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                learned.forEach { share ->
                    Text(
                        stringResource(TasteGenres.label(share.genre.value)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val next = cards.getOrNull(1)
            if (next != null) {
                TasteCardView(
                    card = next,
                    dragX = 0f,
                    dragY = 0f,
                    threshold = threshold,
                    onDetails = {},
                    modifier = Modifier
                        .graphicsLayer(scaleX = 0.94f, scaleY = 0.94f, translationY = 30f, alpha = 0.7f)
                        // Only the top card is there for TalkBack.
                        .clearAndSetSemantics {},
                )
            }
            if (top != null) {
                val seenLabel = stringResource(R.string.taste_seen_it)
                val wantLabel = stringResource(R.string.taste_want_to_watch)
                val nopeLabel = stringResource(R.string.taste_not_interested)
                val skipLabel = stringResource(R.string.taste_dont_know_it)
                val detailsLabel = stringResource(R.string.taste_show_details)
                val spoken = spokenCard(top)
                TasteCardView(
                    card = top,
                    dragX = dragX,
                    dragY = dragY,
                    threshold = threshold,
                    onDetails = { viewModel.openDetails(top) },
                    modifier = Modifier
                        // The lambda form reads the offsets while drawing, so
                        // a drag does not recompose the card every frame.
                        .graphicsLayer {
                            translationX = dragX
                            translationY = dragY
                            rotationZ = if (reduceMotion) 0f else dragX / 40f
                            alpha = if (reduceMotion && leaving != null) 0f else cardAlpha
                        }
                        .pointerInput(topKey) {
                            detectDragGestures(
                                onDragStart = {
                                    settle?.cancel()
                                    velocity.resetTracking()
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    if (leaving == null && !viewModel.openingDetails.value) {
                                        dragX += amount.x
                                        dragY += amount.y
                                        velocity.addPosition(change.uptimeMillis, Offset(dragX, dragY))
                                        val now = verdictFor(dragX, dragY)
                                        if (now != armed) {
                                            armed = now
                                            if (now != null) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                },
                                onDragCancel = {
                                    // Not while a fly-out runs: both would animate the card.
                                    if (leaving == null) {
                                        armed = null
                                        settle = scope.launch {
                                            launch { animate(dragX, 0f) { value, _ -> dragX = value } }
                                            animate(dragY, 0f) { value, _ -> dragY = value }
                                        }
                                    }
                                },
                                onDragEnd = {
                                    val fling = velocity.calculateVelocity()
                                    val verdict = verdictFor(
                                        dragX + fling.x * FLING_PROJECTION,
                                        dragY + fling.y * FLING_PROJECTION,
                                    ) ?: verdictFor(dragX, dragY)
                                    if (verdict != null) {
                                        decide(verdict)
                                    } else {
                                        armed = null
                                        settle = scope.launch {
                                            val spec = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy)
                                            launch { animate(dragX, 0f, animationSpec = spec) { value, _ -> dragX = value } }
                                            animate(dragY, 0f, animationSpec = spec) { value, _ -> dragY = value }
                                        }
                                    }
                                },
                            )
                        }
                        // Merged, so TalkBack focuses the card itself and
                        // offers the four choices as its actions.
                        .semantics(mergeDescendants = true) {
                            contentDescription = spoken
                            onClick(label = detailsLabel) { viewModel.openDetails(top); true }
                            customActions = listOf(
                                CustomAccessibilityAction(seenLabel) { decide(TasteVerdict.SEEN); true },
                                CustomAccessibilityAction(wantLabel) { decide(TasteVerdict.WANT); true },
                                CustomAccessibilityAction(nopeLabel) { decide(TasteVerdict.NOT_INTERESTED); true },
                                CustomAccessibilityAction(skipLabel) { decide(TasteVerdict.SKIP); true },
                            )
                        },
                )
                if (openingDetails) {
                    CircularProgressIndicator()
                }
            } else if (loading) {
                CircularProgressIndicator()
            } else if (failure != null) {
                ErrorView(failure = failure!!, onRetry = viewModel::loadMoreIfNeeded)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text(
                        stringResource(R.string.taste_all_done_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(R.string.taste_all_done_body),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(onClick = viewModel::showSummary, modifier = Modifier.padding(top = 16.dp)) {
                        Text(stringResource(R.string.taste_see_your_taste))
                    }
                }
            }
        }

        // The same four choices as the gestures. Three round buttons and
        // "Don't know" need about 340 dp; on a narrow screen or with large
        // text "Don't know" moves under them.
        val enabled = top != null && leaving == null && !openingDetails
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            val narrow = maxWidth < 340.dp || LocalDensity.current.fontScale > 1.3f
            val dontKnow = @Composable {
                OutlinedButton(onClick = { decide(TasteVerdict.SKIP) }, enabled = enabled) {
                    Text(stringResource(R.string.taste_dont_know), maxLines = 1)
                }
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) 20.dp else 12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundAction(Icons.Outlined.Close, MaterialTheme.colorScheme.caution, stringResource(R.string.taste_not_interested), enabled) {
                        decide(TasteVerdict.NOT_INTERESTED)
                    }
                    if (!narrow) dontKnow()
                    RoundAction(Icons.Outlined.BookmarkBorder, MaterialTheme.colorScheme.primary, stringResource(R.string.taste_want_to_watch), enabled) {
                        decide(TasteVerdict.WANT)
                    }
                    RoundAction(Icons.Outlined.Check, MaterialTheme.colorScheme.positive, stringResource(R.string.taste_seen_it), enabled) {
                        decide(TasteVerdict.SEEN)
                    }
                }
                if (narrow) {
                    Spacer(Modifier.height(8.dp))
                    dontKnow()
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (canMarkStillWatching) {
                AssistChip(
                    onClick = viewModel::markStillWatching,
                    label = { Text(stringResource(R.string.taste_still_watching)) },
                    leadingIcon = {
                        Icon(Icons.Outlined.PlayCircle, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
                    },
                )
            } else {
                Text(
                    stringResource(
                        when (lastAction) {
                            TasteVerdict.SEEN -> R.string.taste_feedback_seen
                            TasteVerdict.WANT -> R.string.taste_feedback_want
                            TasteVerdict.NOT_INTERESTED -> R.string.taste_feedback_not_interested
                            TasteVerdict.SKIP -> R.string.taste_feedback_skipped
                            null -> R.string.taste_feedback_hint
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (unsaved > 0) {
                UnsavedLine(Modifier.padding(top = 4.dp))
            }
        }
    }
}

/** Whether the system's animations are off (Settings › Accessibility › Remove animations). */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
}

@Composable
private fun RoundAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedIconButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(2.dp, tint),
        modifier = Modifier.size(60.dp),
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(28.dp))
    }
}

/** One card: the poster, what the title is, and why it is in the deck. */
@Composable
private fun TasteCardView(
    card: TasteCard,
    dragX: Float,
    dragY: Float,
    threshold: Float,
    onDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The card has a fixed shape: past this font scale the caption would push
    // the title off it. The details screen has the full text at any size.
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)),
    ) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f, matchHeightConstraintsFirst = true)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xFF2A2433)), // a11y: artwork
    ) {
        if (card.posterUrl != null) {
            AsyncImage(
                model = card.posterUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.88f))),
        )
        Stamp(stringResource(R.string.taste_stamp_seen), StampSeenColor, -14f, dragX / threshold, Alignment.TopStart)
        Stamp(stringResource(R.string.taste_stamp_nope), StampNopeColor, 14f, -dragX / threshold, Alignment.TopEnd)
        Stamp(
            stringResource(R.string.taste_stamp_want),
            Color(0xFFCCB7FF), // a11y: artwork
            0f,
            if (abs(dragX) < threshold / 2) -dragY / threshold else 0f,
            Alignment.Center,
        )

        val year = card.releaseDate?.year
        Text(
            (if (card.titleType == TasteCard.TitleType.MOVIE) {
                stringResource(R.string.taste_kind_movie)
            } else {
                stringResource(R.string.taste_kind_one_series)
            }).uppercase() + (year?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(18.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            reasonText(card)?.let { reason ->
                Text(
                    reason,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1D0A3D), // a11y: artwork
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFCCB7FF)) // a11y: artwork
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    // The card says and does this itself for TalkBack: a
                    // button inside it kept the title out of what is read.
                    .clearAndSetSemantics {}
                    .clickable(onClick = onDetails),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        card.title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        Icons.Outlined.ExpandLess,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.2f))
                            .padding(6.dp),
                    )
                }
                val meta = buildList {
                    addAll(card.genres)
                    card.providerRating?.takeIf { it.signum() > 0 }?.let { add("★ " + scoreText(it)) }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(meta, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
                }
                card.overview?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    stringResource(R.string.taste_tap_for_details),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFCCB7FF), // a11y: artwork
                )
            }
        }
    }
    }
}

/** The whole card for TalkBack, the title first. */
@Composable
private fun spokenCard(card: TasteCard): String {
    val kind = stringResource(
        if (card.titleType == TasteCard.TitleType.MOVIE) R.string.taste_kind_movie else R.string.taste_kind_one_series,
    )
    return listOfNotNull(
        card.title,
        kind,
        card.releaseDate?.year?.toString(),
        reasonText(card),
        card.genres.joinToString(", ").ifEmpty { null },
        card.providerRating?.takeIf { it.signum() > 0 }?.let { "★ " + scoreText(it) },
        card.overview?.takeIf { it.isNotBlank() },
    ).joinToString(", ")
}

@Composable
private fun reasonText(card: TasteCard): String? = when (card.reason) {
    TasteCard.Reason.BECAUSE_YOU_LIKED -> card.becauseOf?.let { stringResource(R.string.taste_reason_because, it) }
        ?: stringResource(R.string.taste_reason_picked)
    TasteCard.Reason.YOUR_GENRES -> stringResource(R.string.taste_reason_genres)
    TasteCard.Reason.SOMETHING_NEW -> stringResource(R.string.taste_reason_new)
    TasteCard.Reason.POPULAR, TasteCard.Reason.unknown_default_open_api -> null
}

@Composable
private fun BoxScope.Stamp(text: String, color: Color, angle: Float, strength: Float, alignment: Alignment) {
    val alpha = strength.coerceIn(0f, 1f)
    if (alpha <= 0f) return
    Text(
        text,
        fontSize = 32.sp,
        fontWeight = FontWeight.Black,
        color = color,
        modifier = Modifier
            .align(alignment)
            .padding(horizontal = 20.dp, vertical = 70.dp)
            .graphicsLayer(rotationZ = angle, alpha = alpha)
            .border(4.dp, color, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 4.dp),
    )
}

@Composable
private fun DetailsDecisionBar(onDecide: (TasteVerdict) -> Unit) {
    val padding = PaddingValues(horizontal = 12.dp)
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        // As wide as its words, and the next line for what does not fit:
        // large text, longer languages.
        FlowRow(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            OutlinedButton(onClick = { onDecide(TasteVerdict.NOT_INTERESTED) }, contentPadding = padding) {
                Text(stringResource(R.string.taste_not_interested), maxLines = 1)
            }
            Button(onClick = { onDecide(TasteVerdict.WANT) }, contentPadding = padding) {
                Text(stringResource(R.string.taste_want_it), maxLines = 1)
            }
            OutlinedButton(onClick = { onDecide(TasteVerdict.SEEN) }, contentPadding = padding) {
                Text(stringResource(R.string.taste_seen_it), maxLines = 1)
            }
        }
    }
}

// ---------- Summary ----------

@Composable
private fun SummaryStep(viewModel: TasteViewModel) {
    val unsaved by viewModel.unsaved.collectAsStateWithLifecycle()
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(horizontal = SummaryMargin, vertical = 8.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 32.dp)
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                    .padding(16.dp),
            )
            Text(
                stringResource(if (viewModel.startsAtPicks) R.string.taste_summary_title_updated else R.string.taste_summary_title),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 20.dp),
            )
            val top = profile?.topGenres.orEmpty()
            if (top.isNotEmpty()) {
                val names = top.take(3).map { stringResource(TasteGenres.label(it.genre.value)) }
                Text(
                    stringResource(R.string.taste_summary_line, andList(names)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            StillWatching(viewModel)
            // A tick above may be one of them.
            if (unsaved > 0) UnsavedLine(Modifier.padding(top = 12.dp))
            profile?.let { p ->
                Text(
                    stringResource(R.string.taste_so_far).uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
                val counts = @Composable { tile: Modifier ->
                    CountTile(p.seen, stringResource(R.string.taste_count_seen), MaterialTheme.colorScheme.positive, tile)
                    CountTile(p.want, stringResource(R.string.taste_count_want), MaterialTheme.colorScheme.primary, tile)
                    CountTile(p.notInterested, stringResource(R.string.taste_not_interested), MaterialTheme.colorScheme.caution, tile)
                }
                // Under each other with large text, where a third of the
                // width broke words in the middle.
                if (LocalDensity.current.fontScale >= 1.3f) {
                    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        counts(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        counts(Modifier.weight(1f))
                    }
                }
                if (top.isNotEmpty()) {
                    Text(
                        stringResource(R.string.taste_top_genres).uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 26.dp),
                    )
                    val max = top.first().share.coerceAtLeast(0.0001)
                    top.take(4).forEach { share ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(TasteGenres.label(share.genre.value)),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.width(120.dp),
                            )
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth((share.share / max).toFloat().coerceIn(0.05f, 1f))
                                        .height(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                        }
                    }
                }
            }
            Row(
                Modifier
                    .padding(top = 26.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.taste_summary_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Button(
            onClick = { viewModel.close(skipped = false) },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp),
        ) {
            Text(stringResource(if (viewModel.startsAtPicks) R.string.taste_done else R.string.taste_go_to_up_next))
        }
        TextButton(
            onClick = { viewModel.goTo(TasteStep.DECK) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        ) {
            Text(stringResource(R.string.taste_keep_swiping))
        }
    }
}

/** Some answers did not reach the server, also after trying again. */
@Composable
private fun UnsavedLine(modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier,
    ) {
        Icon(
            Icons.Outlined.WifiOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.caution,
            modifier = Modifier.size(16.dp),
        )
        Text(
            stringResource(R.string.taste_unsaved),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.caution,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The series marked as watched, to pick the ones still being watched (#416):
 * those go to Up Next, which would otherwise be empty after the setup.
 */
@Composable
private fun StillWatching(viewModel: TasteViewModel) {
    val large = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val history by viewModel.history.collectAsStateWithLifecycle()
    val series = history.filter { it.watchedSeries }
    if (series.isEmpty()) return
    Text(
        stringResource(R.string.taste_still_title),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 26.dp).semantics { heading() },
    )
    Text(
        stringResource(R.string.taste_still_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    LazyRow(
        // Over the screen's margin to its edge, starting in line with the text.
        modifier = Modifier
            .layout { measurable, constraints ->
                val margin = SummaryMargin.roundToPx()
                val wide = constraints.maxWidth + 2 * margin
                val row = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
                layout(constraints.maxWidth, row.height) { row.place(-margin, 0) }
            }
            .padding(top = 12.dp),
        contentPadding = PaddingValues(horizontal = SummaryMargin),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(series, key = { viewModel.key(it.card) }) { swiped ->
            Column(
                Modifier
                    // Grows with the text under it, as the cast's photos do.
                    .width(96.dp * large)
                    .clip(MaterialTheme.shapes.small)
                    // One checkbox for TalkBack, read with the series' name.
                    .toggleable(
                        value = swiped.stillWatching,
                        role = Role.Checkbox,
                        onValueChange = { viewModel.setStillWatching(viewModel.key(swiped.card), it) },
                    ),
            ) {
                Box {
                    Poster(
                        url = swiped.card.posterUrl,
                        title = swiped.card.title,
                        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                    )
                    SelectionMark(
                        selected = swiped.stillWatching,
                        onArtwork = true,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    )
                }
                Text(
                    swiped.card.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = if (large > 1.3f) 4 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun CountTile(count: Int, label: String, tint: Color, modifier: Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(14.dp),
    ) {
        Text(count.toString(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = tint)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
}

/** "crime, sci-fi and comedy", in the app's language. */
@Composable
private fun andList(names: List<String>): String {
    val locale = LocalConfiguration.current.locales[0]
    return android.icu.text.ListFormatter.getInstance(locale).format(names)
}
