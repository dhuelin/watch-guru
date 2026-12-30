package dev.huelin.watchguru.ui.signin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.diagnostics.Diagnostics
import dev.huelin.watchguru.ui.profile.openWeb
import dev.huelin.watchguru.ui.signin.EmailSignIn.Step

/**
 * Sign up, sign in and reset a password with an email address (#213), as a
 * full-screen dialog over the welcome.
 *
 * One dialog, five steps, so Close always leaves. The fields carry autofill
 * content types, so Google Password Manager (or another autofill service)
 * fills them, suggests a strong password when signing up, offers to save it,
 * and fills the mailed code.
 *
 * Shown in the welcome's dark theme (#462): signing in is one look.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmailSignInDialog(flow: EmailSignIn, onClose: () -> Unit) {
    val state by flow.state.collectAsStateWithLifecycle()
    val autofill = LocalAutofillManager.current
    // Leaving after a session arrived is the moment to offer saving the
    // password; leaving by Close discards what was typed.
    DisposableEffect(flow) {
        onDispose {
            if (flow.state.value.signedIn) autofill?.commit() else autofill?.cancel()
        }
    }
    // A code is good only here: closing the step by accident would waste it.
    val leave = { if (state.awaitsCode) flow.askToDiscard(true) else onClose() }
    Dialog(
        onDismissRequest = { if (!state.busy) leave() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Its own window, with its own system bars: light icons, as on the
        // welcome, whatever the phone's theme.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Back walks to sign in from the side steps, then closes.
            BackHandler(enabled = state.step == Step.SIGN_UP || state.step == Step.FORGOT) {
                flow.show(Step.SIGN_IN)
            }
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(stringResource(title(state.step))) },
                        navigationIcon = {
                            IconButton(onClick = leave, enabled = !state.busy) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.taste_close))
                            }
                        },
                    )
                },
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .imePadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Form(state, flow)
                }
            }
        }
        if (state.asksToDiscard) {
            DiscardCode(onDiscard = onClose, onKeep = { flow.askToDiscard(false) })
        }
    }
}

@Composable
private fun DiscardCode(onDiscard: () -> Unit, onKeep: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.email_signin_discard_title)) },
        text = { Text(stringResource(R.string.email_signin_discard_text)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(stringResource(R.string.email_signin_discard), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onKeep) { Text(stringResource(R.string.email_signin_keep)) }
        },
    )
}

@Composable
private fun Form(state: EmailSignIn.State, flow: EmailSignIn) {
    val context = LocalContext.current
    val first = remember { FocusRequester() }
    val codeStep = state.awaitsCode
    LaunchedEffect(state.step) { runCatching { first.requestFocus() } }

    Column(
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        explanation(state)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        OutlinedTextField(
            value = state.email,
            onValueChange = flow::onEmail,
            label = { Text(stringResource(R.string.email_signin_email)) },
            singleLine = true,
            // Once a code is on its way, the address it went to stays put.
            enabled = !codeStep,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = if (state.step == Step.FORGOT) ImeAction.Go else ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(onGo = { flow.submit() }),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentType = ContentType.EmailAddress + ContentType.Username }
                .then(if (codeStep) Modifier else Modifier.focusRequester(first)),
        )

        if (codeStep) {
            OutlinedTextField(
                value = state.code,
                onValueChange = flow::enterCode,
                label = { Text(stringResource(R.string.email_signin_code)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = if (state.step == Step.VERIFY && !state.asksPassword) ImeAction.Go else ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(onGo = { flow.submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(first)
                    .semantics { contentType = ContentType.SmsOtpCode },
            )
        }

        if (state.step == Step.SIGN_IN || state.step == Step.SIGN_UP || state.step == Step.RESET || state.asksPassword) {
            val newPassword = state.step == Step.SIGN_UP || state.step == Step.RESET
            // Hidden again on the next step, and never kept.
            var passwordShown by remember(state.step) { mutableStateOf(false) }
            OutlinedTextField(
                value = state.password,
                onValueChange = flow::onPassword,
                label = {
                    Text(stringResource(if (state.step == Step.RESET) R.string.email_signin_new_password else R.string.email_signin_password))
                },
                supportingText = when {
                    newPassword -> { { Text(stringResource(R.string.email_signin_password_hint)) } }
                    state.asksPassword -> { { Text(stringResource(R.string.email_signin_password_again)) } }
                    else -> null
                },
                singleLine = true,
                visualTransformation = if (passwordShown) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { passwordShown = !passwordShown }) {
                        Icon(
                            if (passwordShown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = stringResource(
                                if (passwordShown) R.string.cd_hide_password else R.string.cd_show_password,
                            ),
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { flow.submit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentType = if (newPassword) ContentType.NewPassword else ContentType.Password },
            )
        }

        state.error?.let {
            Text(
                text = words(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                // Announced when it appears, as on the welcome screen.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        state.notice?.let {
            Text(
                text = stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        Button(
            onClick = flow::submit,
            enabled = state.canSubmit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            if (state.busy) {
                val loading = stringResource(R.string.cd_loading)
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .semantics { contentDescription = loading },
                    strokeWidth = 2.dp,
                )
            } else {
                Text(stringResource(primary(state.step)))
            }
        }

        when (state.step) {
            Step.SIGN_IN -> {
                Link(stringResource(R.string.email_signin_forgot)) { flow.show(Step.FORGOT) }
                Link(stringResource(R.string.email_signin_to_sign_up)) { flow.show(Step.SIGN_UP) }
            }
            Step.SIGN_UP -> {
                Link(stringResource(R.string.email_signin_to_sign_in)) { flow.show(Step.SIGN_IN) }
                Link(stringResource(R.string.help_privacy_policy)) { openWeb(context, Diagnostics.PRIVACY_POLICY) }
            }
            Step.VERIFY, Step.RESET -> Link(
                if (state.resendIn > 0) {
                    stringResource(R.string.email_signin_resend_in, state.resendIn)
                } else {
                    stringResource(R.string.email_signin_resend)
                },
                enabled = state.canResend,
            ) { flow.resendCode() }
            Step.FORGOT -> Link(stringResource(R.string.email_signin_back)) { flow.show(Step.SIGN_IN) }
        }
    }
}

@Composable
private fun Link(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(label)
    }
}

@Composable
private fun words(message: EmailSignIn.Message): String {
    val first = message.count?.let { pluralStringResource(message.text, it, it) } ?: stringResource(message.text)
    return message.more?.let { "$first ${stringResource(it)}" } ?: first
}

@Composable
private fun explanation(state: EmailSignIn.State): String? = when (state.step) {
    Step.VERIFY -> stringResource(R.string.email_signin_verify_explanation, state.trimmedEmail)
    Step.FORGOT -> stringResource(R.string.email_signin_forgot_explanation)
    Step.RESET -> stringResource(R.string.email_signin_reset_explanation, state.trimmedEmail)
    else -> null
}

private fun title(step: Step): Int = when (step) {
    Step.SIGN_IN -> R.string.email_signin_title
    Step.SIGN_UP -> R.string.email_signin_create
    Step.VERIFY -> R.string.email_signin_check_title
    Step.FORGOT, Step.RESET -> R.string.email_signin_reset_title
}

private fun primary(step: Step): Int = when (step) {
    Step.SIGN_IN -> R.string.email_signin_sign_in
    Step.SIGN_UP -> R.string.email_signin_create
    Step.VERIFY -> R.string.email_signin_confirm
    Step.FORGOT -> R.string.email_signin_send_code
    Step.RESET -> R.string.email_signin_set_password
}
