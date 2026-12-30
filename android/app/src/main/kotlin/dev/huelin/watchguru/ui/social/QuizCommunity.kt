package dev.huelin.watchguru.ui.social

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.FlagQuiz
import dev.huelin.watchguru.api.models.QuizSummaryResponse
import dev.huelin.watchguru.data.QuizLevel
import dev.huelin.watchguru.ui.theme.caution
import dev.huelin.watchguru.ui.theme.positive
import java.util.Locale

/** How hard the author says the quiz is. */
internal val QuizSummaryResponse.level: QuizLevel get() = QuizLevel.of(difficulty.value) ?: QuizLevel.MEDIUM

/** What most players said, once enough have. */
internal val QuizSummaryResponse.playerLevel: QuizLevel? get() = QuizLevel.of(playerDifficulty?.value)

/** What the caller said, if they rated it. */
internal val QuizSummaryResponse.yourLevel: QuizLevel? get() = QuizLevel.of(yourDifficulty?.value)

@StringRes
internal fun levelLabel(level: QuizLevel): Int = when (level) {
    QuizLevel.EASY -> R.string.social_quiz_level_easy
    QuizLevel.MEDIUM -> R.string.social_quiz_level_medium
    QuizLevel.HARD -> R.string.social_quiz_level_hard
}

@Composable
private fun levelColor(level: QuizLevel): Color = when (level) {
    QuizLevel.EASY -> MaterialTheme.colorScheme.positive
    QuizLevel.MEDIUM -> MaterialTheme.colorScheme.caution
    QuizLevel.HARD -> MaterialTheme.colorScheme.error
}

/** "Season 1 only", "Seasons 1–3"; null for the whole series or a film. */
@Composable
internal fun seasonScope(upToSeason: Int?): String? = when (upToSeason) {
    null -> null
    1 -> stringResource(R.string.social_quiz_season_one)
    else -> stringResource(R.string.social_quiz_seasons, upToSeason)
}

@StringRes
internal fun flagLabel(reason: FlagQuiz.Reason): Int = when (reason) {
    FlagQuiz.Reason.WRONG_ANSWER -> R.string.social_quiz_flag_wrong_answer
    FlagQuiz.Reason.UNCLEAR -> R.string.social_quiz_flag_unclear
    FlagQuiz.Reason.SPOILER -> R.string.social_quiz_flag_spoiler
    FlagQuiz.Reason.OFFENSIVE -> R.string.social_quiz_flag_offensive
    FlagQuiz.Reason.SPAM -> R.string.social_quiz_flag_spam
    FlagQuiz.Reason.WRONG_TITLE -> R.string.social_quiz_flag_wrong_title
    FlagQuiz.Reason.DUPLICATE -> R.string.social_quiz_flag_duplicate
    FlagQuiz.Reason.OTHER, FlagQuiz.Reason.unknown_default_open_api -> R.string.social_quiz_flag_other
}

/** The reasons that fit one question, as the server takes them. */
private val QUESTION_REASONS = listOf(
    FlagQuiz.Reason.WRONG_ANSWER, FlagQuiz.Reason.UNCLEAR, FlagQuiz.Reason.SPOILER,
    FlagQuiz.Reason.OFFENSIVE, FlagQuiz.Reason.OTHER,
)

/** The reasons that fit a whole quiz. */
private val QUIZ_REASONS = listOf(
    FlagQuiz.Reason.OFFENSIVE, FlagQuiz.Reason.SPAM, FlagQuiz.Reason.SPOILER,
    FlagQuiz.Reason.WRONG_TITLE, FlagQuiz.Reason.DUPLICATE, FlagQuiz.Reason.OTHER,
)

/** Before taking a quiz only what shows on its face can be judged. */
private val UNTAKEN_QUIZ_REASONS = listOf(FlagQuiz.Reason.OFFENSIVE, FlagQuiz.Reason.SPAM)

/** A small coloured capsule: how hard a quiz is. */
@Composable
internal fun DifficultyPill(level: QuizLevel) {
    Text(
        text = stringResource(levelLabel(level)),
        style = MaterialTheme.typography.labelSmall,
        color = levelColor(level),
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Average stars and how many gave them, "★ 4.3 (12)"; nothing before anybody rated. */
@Composable
internal fun StarsSummary(average: Double?, count: Int) {
    if (average == null || count == 0) return
    val shown = String.format(LocalLocale.current.platformLocale, "%.1f", average)
    val spoken = pluralStringResource(R.plurals.social_quiz_rated_spoken, count, shown, count)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
    ) {
        Icon(Icons.Filled.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
        Text(" $shown ($count)", style = MaterialTheme.typography.labelSmall)
    }
}

/** The difficulty, stars, season scope and warnings of one quiz, in one line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuizBadges(item: QuizSummaryResponse) {
    // Wraps rather than overflows on a narrow screen or at a large font size.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        DifficultyPill(item.playerLevel ?: item.level)
        StarsSummary(item.averageStars, item.ratingCount)
        seasonScope(item.upToSeason)?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (item.spoilerRisk) {
            Text(
                stringResource(R.string.social_quiz_spoilers),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.caution,
            )
        }
        if (item.hidden) {
            Text(
                stringResource(R.string.social_quiz_hidden),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Easy, Medium, Hard as one row of segmented buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LevelPicker(selected: QuizLevel?, onSelect: (QuizLevel) -> Unit, modifier: Modifier = Modifier) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        QuizLevel.entries.forEachIndexed { index, level ->
            SegmentedButton(
                selected = selected == level,
                onClick = { onSelect(level) },
                shape = SegmentedButtonDefaults.itemShape(index, QuizLevel.entries.size),
            ) { Text(stringResource(levelLabel(level))) }
        }
    }
}

/**
 * After a quiz: the player's stars and how hard it felt. Each tap is sent at
 * once, and either may be changed later.
 */
@Composable
internal fun RateQuizCard(
    stars: Int?,
    level: QuizLevel?,
    onStars: (Int) -> Unit,
    onLevel: (QuizLevel) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.social_quiz_rate_title), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.selectableGroup()) {
            for (value in 1..5) {
                val filled = value <= (stars ?: 0)
                val label = pluralStringResource(R.plurals.social_quiz_stars, value, value)
                IconButton(
                    onClick = { onStars(value) },
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = stars == value
                    },
                ) {
                    Icon(
                        imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription = label,
                        tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Text(
            stringResource(R.string.social_quiz_rate_level),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
        )
        LevelPicker(level, onLevel)
        Text(
            stringResource(R.string.social_quiz_rate_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * Flagging a quiz ([question] null) or one question of it: a reason that
 * fits and an optional note. Enough players' flags hide it until it is fixed.
 */
@Composable
internal fun FlagQuizDialog(
    question: String?,
    taken: Boolean,
    onSend: (FlagQuiz.Reason, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var reason by rememberSaveable { mutableStateOf<FlagQuiz.Reason?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (question == null) R.string.social_quiz_flag_quiz else R.string.social_quiz_flag_question))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (question != null) {
                    Text(question, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                }
                Column(Modifier.selectableGroup()) {
                    when {
                        question != null -> QUESTION_REASONS
                        taken -> QUIZ_REASONS
                        else -> UNTAKEN_QUIZ_REASONS
                    }.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(selected = option == reason, role = Role.RadioButton) { reason = option }
                                .padding(vertical = 4.dp),
                        ) {
                            RadioButton(selected = option == reason, onClick = null)
                            Text(stringResource(flagLabel(option)), modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.replace('\n', ' ').take(200) },
                    label = { Text(stringResource(R.string.social_quiz_flag_note)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Text(
                    stringResource(R.string.social_quiz_flag_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = reason != null,
                onClick = {
                    val chosen = reason ?: return@TextButton
                    onDismiss()
                    onSend(chosen, note)
                },
            ) { Text(stringResource(R.string.social_report_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
