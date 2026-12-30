package dev.huelin.watchguru.ui.signin

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.diagnostics.Diagnostics
import dev.huelin.watchguru.ui.profile.openWeb
import dev.huelin.watchguru.ui.theme.WatchGuruTheme

/**
 * The screen shown when there is no usable token: the app's welcome.
 *
 * Deliberately sparse. There is nothing to configure, and Apple and Google
 * need no account to be created first, so the only thing to do here is sign
 * in; email and password (#213) opens its own dialog. What it does have is the brand: this is the first screen anyone
 * sees, so it leads with the logo, not a stock icon.
 *
 * Always dark, whatever the appearance setting. The logo is drawn for a dark
 * ground (its "watch" is white), and a welcome that followed a light theme
 * would put white letters on white. Dynamic colour stays off here too: the
 * logo's violet is the point.
 */
@Composable
fun SignInScreen(
    state: AuthState,
    onSignIn: () -> Unit,
    /** Null hides Apple's button: see APPLE_SIGN_IN in build.gradle.kts. */
    onSignInWithApple: (() -> Unit)?,
    modifier: Modifier = Modifier,
    appleSigningIn: Boolean = false,
    /** Opens the email and password dialog (#213). */
    onSignInWithEmail: (() -> Unit)? = null,
) {
    WatchGuruTheme(darkTheme = true, dynamicColor = false) {
        val colors = MaterialTheme.colorScheme
        val glow = colors.primary.copy(alpha = 0.24f)
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(colors.background)
                .drawBehind {
                    // A glow of the brand violet behind where the logo sits.
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(glow, glow.copy(alpha = 0f)),
                            center = Offset(size.width / 2f, size.height * 0.22f),
                            radius = size.width * 0.95f,
                        ),
                    )
                },
        ) {
            val logoMaxHeight = maxHeight * 0.3f
            val stackHighlights = LocalDensity.current.fontScale >= 1.5f
            // The sign-in button is pinned to the bottom and the brand scrolls
            // above it, so the one thing to do here is on screen even on a
            // small phone at a large font scale.
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    // Centred when it fits, scrolling when it does not: the
                    // minimum height is what makes Arrangement.Center work
                    // inside a scroll.
                    val brandMinHeight = maxHeight
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = brandMinHeight)
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.watch_guru_logo),
                            contentDescription = stringResource(R.string.app_name),
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .heightIn(max = logoMaxHeight),
                        )
                        Text(
                            text = stringResource(R.string.welcome_headline),
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.onBackground,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .padding(top = 24.dp)
                                .semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.welcome_subtitle),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .padding(top = 10.dp),
                        )
                        val highlights = listOf(
                            Icons.Filled.PlayCircle to R.string.welcome_highlight_up_next,
                            Icons.Filled.LiveTv to R.string.welcome_highlight_where,
                            Icons.Filled.Groups to R.string.welcome_highlight_friends,
                        )
                        if (stackHighlights) {
                            Column(
                                modifier = Modifier.padding(top = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                highlights.forEach { (icon, label) ->
                                    Highlight(icon, stringResource(label), stacked = true)
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .widthIn(max = 520.dp)
                                    .fillMaxWidth()
                                    .padding(top = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                highlights.forEach { (icon, label) ->
                                    Highlight(icon, stringResource(label), stacked = false, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .padding(start = 28.dp, end = 28.dp, top = 12.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (onSignInWithApple != null) {
                        SignInButton(
                            label = stringResource(R.string.action_sign_in_apple),
                            // Only once the browser has come back: a spinner
                            // while Apple's page is open would wait on a page the
                            // user may simply leave.
                            busy = state == AuthState.SigningIn && appleSigningIn,
                            enabled = state != AuthState.SigningIn,
                            onClick = onSignInWithApple,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                    SignInButton(
                        label = stringResource(R.string.action_sign_in_google),
                        busy = state == AuthState.SigningIn && !appleSigningIn,
                        enabled = state != AuthState.SigningIn,
                        onClick = onSignIn,
                    )

                    // For people without Apple or Google, or who would
                    // rather not use them (#213). Quieter than the two above.
                    if (onSignInWithEmail != null) {
                        TextButton(
                            onClick = onSignInWithEmail,
                            enabled = state != AuthState.SigningIn,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onBackground),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.action_continue_with_email),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }

                    if (state is AuthState.Failed) {
                        Text(
                            text = stringResource(state.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                            textAlign = TextAlign.Center,
                            // Announced when it appears: a failure the user cannot see is
                            // indistinguishable from the button doing nothing.
                            modifier = Modifier
                                .padding(top = 10.dp)
                                .semantics { liveRegion = LiveRegionMode.Assertive },
                        )
                    }

                    // Before there is an account, not only in Settings (#470).
                    val context = LocalContext.current
                    TextButton(
                        onClick = { openWeb(context, Diagnostics.PRIVACY_POLICY) },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
                    ) {
                        Text(
                            text = stringResource(R.string.help_privacy_policy),
                            style = MaterialTheme.typography.bodySmall,
                            textDecoration = TextDecoration.Underline,
                        )
                    }

                    Text(
                        text = stringResource(R.string.tmdb_attribution),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * A white sign-in button on the dark welcome, like the platform sign-in
 * buttons it stands in for, and still white while it signs in: the default
 * disabled grey would all but vanish on this ground, spinner and all. White
 * itself, not the theme's light grey: Google and Apple both ask for it.
 */
@Composable
private fun SignInButton(
    label: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = Color.Black,
            disabledContainerColor = Color.White,
            disabledContentColor = Color.Black,
        ),
        modifier = modifier
            .fillMaxWidth()
            // Grows with its label: at large text it takes two lines (#462).
            .heightIn(min = 54.dp),
    ) {
        if (busy) {
            val progressLabel = stringResource(R.string.sign_in_progress)
            CircularProgressIndicator(
                modifier = Modifier
                    .size(20.dp)
                    .semantics { contentDescription = progressLabel },
                strokeWidth = 2.dp,
                color = Color.Black,
            )
        } else {
            Text(text = label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
}

/** One of the three things the app is for, under the tagline. */
@Composable
private fun Highlight(
    icon: ImageVector,
    label: String,
    stacked: Boolean,
    modifier: Modifier = Modifier,
) {
    val badge = @Composable {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
    val text = @Composable { textModifier: Modifier ->
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = if (stacked) TextAlign.Start else TextAlign.Center,
            modifier = textModifier,
        )
    }
    if (stacked) {
        Row(
            modifier = modifier.semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            badge()
            text(Modifier)
        }
    } else {
        Column(
            modifier = modifier.semantics(mergeDescendants = true) {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            badge()
            text(Modifier.padding(top = 8.dp))
        }
    }
}
