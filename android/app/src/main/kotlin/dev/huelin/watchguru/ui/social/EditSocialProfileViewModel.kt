package dev.huelin.watchguru.ui.social

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.huelin.watchguru.api.models.HandleCheckResponse
import dev.huelin.watchguru.api.models.SocialStatusResponse
import dev.huelin.watchguru.api.models.Visibility
import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.data.SocialRepository
import dev.huelin.watchguru.ui.components.UiState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Creating the social profile, or changing it.
 *
 * Nothing is filled in from the account. The sign-in name is usually a legal
 * name, and putting it in front of strangers is a choice the user makes by
 * typing it, not a default they have to notice and undo.
 */
@HiltViewModel
class EditSocialProfileViewModel @Inject constructor(
    private val social: SocialRepository,
) : ViewModel() {

    data class Form(
        val handle: String = "",
        val name: String = "",
        val visibility: Visibility = Visibility.APPROVED,
        val accepted: Boolean = false,
        val shareWatching: Boolean = false,
        val webProfile: Boolean = false,
    ) {
        /**
         * Whether the server could take it as it stands. A visibility this
         * build does not know (#438) cannot be sent: one has to be chosen.
         */
        fun complete(check: HandleCheckResponse.Result?): Boolean =
            handle.length >= 3 && name.isNotBlank() && visibility != Visibility.unknown_default_open_api &&
                check != HandleCheckResponse.Result.TAKEN &&
                check != HandleCheckResponse.Result.NOT_ALLOWED &&
                check != HandleCheckResponse.Result.INVALID
    }

    private val _status = MutableStateFlow<UiState<SocialStatusResponse>>(UiState.Loading)
    val status: StateFlow<UiState<SocialStatusResponse>> = _status.asStateFlow()

    private val _form = MutableStateFlow(Form())
    val form: StateFlow<Form> = _form.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    /** Why the last save was refused, shown under the form until the next edit. */
    private val _failure = MutableStateFlow<ApiResult.Failure?>(null)
    val failure: StateFlow<ApiResult.Failure?> = _failure.asStateFlow()

    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved.asStateFlow()

    /** What the server says about the handle as typed, once typing pauses. */
    private val _handleCheck = MutableStateFlow<HandleCheckResponse.Result?>(null)
    val handleCheck: StateFlow<HandleCheckResponse.Result?> = _handleCheck.asStateFlow()

    /** The form as loaded, to tell whether closing it would lose anything. */
    private var original = Form()

    /** Whether leaving with this form would throw away edits; the guideline tick does not count. */
    fun hasChanges(form: Form): Boolean = form.copy(accepted = false) != original

    init {
        load()
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            _form.map { it.handle }.distinctUntilChanged().onEach { _handleCheck.value = null }
                .debounce(HANDLE_CHECK_DELAY_MS)
                .collectLatest { handle ->
                    if (handle.length < 3) return@collectLatest
                    _handleCheck.value = (social.checkHandle(handle) as? ApiResult.Success)?.value
                }
        }
    }

    fun load() {
        viewModelScope.launch {
            _status.value = UiState.Loading
            when (val result = social.status()) {
                is ApiResult.Success -> {
                    result.value.profile?.let { own ->
                        _form.value = Form(own.handle, own.name, own.visibility, accepted = false,
                            shareWatching = own.shareWatching, webProfile = own.webProfile == true)
                    }
                    original = _form.value.copy(accepted = false)
                    _status.value = UiState.Content(result.value)
                }
                is ApiResult.Failure -> _status.value = UiState.Error(result)
            }
        }
    }

    /** Whether this save must carry an agreement to the guidelines. */
    fun needsAgreement(status: SocialStatusResponse): Boolean =
        status.profile?.guidelinesAccepted != true

    /**
     * Lower case, and only the characters a handle may hold, as the user types:
     * what they see is what others will find, and a refused save for a space
     * or a capital would be a round trip for nothing.
     */
    fun setHandle(value: String) = edit { copy(handle = cleanHandle(value)) }
    fun setName(value: String) = edit { copy(name = value.takeCodePoints(50)) }
    // The server switches the web page off with "Only me"; show it here first.
    fun setVisibility(value: Visibility) = edit {
        copy(visibility = value, webProfile = webProfile && value != Visibility.ONLY_ME)
    }
    fun setAccepted(value: Boolean) = edit { copy(accepted = value) }
    fun setShareWatching(value: Boolean) = edit { copy(shareWatching = value) }
    fun setWebProfile(value: Boolean) = edit { copy(webProfile = value && visibility != Visibility.ONLY_ME) }

    private fun edit(change: Form.() -> Form) {
        _form.update(change)
        _failure.value = null
    }

    fun save() {
        val status = (_status.value as? UiState.Content)?.value ?: return
        val form = _form.value
        val agreement = if (needsAgreement(status)) {
            if (!form.accepted) return
            status.guidelinesVersion
        } else {
            null
        }
        viewModelScope.launch {
            _saving.value = true
            when (val result = social.saveProfile(
                form.handle, form.name.trim(), form.visibility, agreement, form.shareWatching,
                form.webProfile && form.visibility != Visibility.ONLY_ME,
            )) {
                is ApiResult.Success -> _saved.value = true
                is ApiResult.Failure -> _failure.value = result
            }
            _saving.value = false
        }
    }
}

private const val HANDLE_CHECK_DELAY_MS = 400L

internal fun cleanHandle(value: String): String =
    value.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(30)

/**
 * At most [count] characters as the server counts them, code points, never
 * cutting an emoji in half.
 */
internal fun String.takeCodePoints(count: Int): String =
    if (codePointCount(0, length) <= count) this else substring(0, offsetByCodePoints(0, count))
