package dev.huelin.watchguru.ui.components

import android.os.Build
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

/**
 * Something was recorded: with the tap, not with the server's answer, since
 * it is the tap that has to feel certain (docs/DESIGN.md, "Motion").
 *
 * Android 11 has a vibration of its own for this and for [refuse]; before it
 * the one for a long press is the closest every phone knows.
 */
fun HapticFeedback.confirm() = performHapticFeedback(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackType.Confirm else HapticFeedbackType.LongPress,
)

/** Something was not recorded after all. */
fun HapticFeedback.refuse() = performHapticFeedback(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackType.Reject else HapticFeedbackType.LongPress,
)
