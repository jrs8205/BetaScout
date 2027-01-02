package org.jarsi.betascout.ui.search

import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.settings.SettingsRepository

internal data class PlayState(
    val enabled: Boolean? = null,
    val saving: Boolean = false,
    val failed: Boolean = false,
    val loading: Boolean = false,
    val page: PlayPage? = null,
)

internal fun playLanguage(locale: Locale) = when (locale.language) {
    "fi", "de", "es", "fr", "it" -> locale.language
    "pt" -> "pt-BR"
    else -> "en"
}

internal class PlaySearch(
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val request: suspend (String, String) -> PlayPage = PublicPlayClient.shared::search,
    private val remaining: () -> Long = PublicPlayClient.shared::remainingMs,
) {
    private val display = MutableStateFlow(PlayState())
    val state = display.asStateFlow()

    private var language: String? = null
    private var visible = false
    private var active: Job? = null
    private var pending: Job? = null
    private var currentKey: Pair<String, String>? = null
    private var interrupted: String? = null
    private var last: Pair<String, String>? = null
    private var lastPage: PlayPage? = null
    private var timer: Job? = null

    init {
        scope.launch {
            settings.playSearch.collect { value ->
                if (value != true) invalidate()
                display.update { it.copy(enabled = value, failed = value == null) }
                if (value == true) showPause()
            }
        }
    }

    fun toggle(value: Boolean) {
        val current = display.value
        if (current.saving || current.enabled == null || value == current.enabled) return
        invalidate()
        display.update { it.copy(saving = true, failed = false) }
        scope.launch {
            try {
                settings.setPlaySearch(value)
                display.update { it.copy(enabled = value, saving = false) }
                showPause()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                display.update { it.copy(saving = false, failed = true) }
            }
        }
    }

    fun enter(locale: Locale) {
        val next = playLanguage(locale)
        val restart = interrupted
        interrupted = null
        if (language != next) edit()
        language = next
        visible = true
        if (restart != null) edit(restart) else showPause()
    }

    fun leave() {
        if (!visible) return
        if (pending?.isActive == true || display.value.loading) {
            interrupted = currentKey?.first
            currentKey = null
        }
        visible = false
        pending?.cancel()
        active?.cancel()
        timer?.cancel()
        display.update { it.copy(loading = false) }
    }

    private fun invalidate() {
        interrupted = null
        currentKey = null
        last = null
        lastPage = null
        pending?.cancel()
        active?.cancel()
        timer?.cancel()
        display.update { it.copy(page = null, loading = false) }
    }

    fun edit(words: String = "") {
        interrupted = null
        val key = language?.let { words.trim() to it }
        if (key != null && key == currentKey) return
        currentKey = key
        pending?.cancel()
        active?.cancel()
        display.update { it.copy(page = null, loading = false) }
        if (showPause() || !allowed(words)) return
        if (key == last) {
            display.update { it.copy(page = lastPage) }
            return
        }
        pending = scope.launch {
            delay(1000)
            pending = null
            if (currentKey == key && last != key) submit(words)
        }
    }

    private fun allowed(words: String): Boolean {
        val trimmed = words.trim()
        return visible && display.value.enabled == true && !display.value.saving &&
            trimmed.codePointCount(0, trimmed.length) >= 3 && !org.jarsi.betascout.domain.localInput(words)
    }

    private fun showPause(): Boolean {
        timer?.cancel()
        if (!visible || display.value.enabled != true) return false
        val wait = remaining()
        if (wait <= 0L) {
            if (display.value.page?.trouble == Trouble.PAUSED) display.update { it.copy(page = null) }
            return false
        }
        display.update { it.copy(page = PlayPage(trouble = Trouble.PAUSED), loading = false) }
        timer = scope.launch {
            delay(wait)
            showPause()
        }
        return true
    }

    fun submit(words: String) {
        pending?.cancel()
        val lang = language ?: return
        if (!allowed(words) || display.value.loading || showPause()) return
        val key = words.trim() to lang
        currentKey = key
        if (key == last && lastPage != null && lastPage?.trouble == null) {
            display.update { it.copy(page = lastPage) }
            return
        }
        display.update { it.copy(loading = true, failed = false, page = null) }
        active = scope.launch {
            try {
                if (!settings.readPlaySearch()) {
                    display.update { it.copy(enabled = false, loading = false) }
                    return@launch
                }
                ensureActive()
                // Only a finished request can suppress the next delay. Discard a
                // previous error too if this is an explicit retry of that key.
                if (key == last) {
                    last = null
                    lastPage = null
                }
                val response = request(key.first, lang)
                ensureActive()
                // The timer owns the pause. It must never become a reusable result.
                last = key.takeUnless { response.trouble == Trouble.PAUSED }
                lastPage = response.takeIf { last != null }
                display.update { it.copy(page = response, loading = false) }
                showPause()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                last = key
                lastPage = null
                display.update { it.copy(loading = false, failed = true) }
            }
        }
    }
}
