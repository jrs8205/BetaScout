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
        if (language != next) edit()
        language = next
        visible = true
        showPause()
    }

    fun leave() {
        visible = false
        active?.cancel()
        timer?.cancel()
        display.update { it.copy(loading = false) }
    }

    private fun invalidate() {
        active?.cancel()
        timer?.cancel()
        display.update { it.copy(page = null, loading = false) }
    }

    fun edit() {
        invalidate()
        showPause()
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
        val current = display.value
        val lang = language ?: return
        if (!visible || current.enabled != true || current.saving || current.loading || words.isBlank()) return
        if (showPause()) return
        display.update { it.copy(loading = true, failed = false, page = null) }
        active = scope.launch {
            try {
                if (!settings.readPlaySearch()) {
                    display.update { it.copy(enabled = false, loading = false) }
                    return@launch
                }
                ensureActive()
                val response = request(words.trim(), lang)
                ensureActive()
                display.update { it.copy(page = response, loading = false) }
                showPause()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                display.update { it.copy(loading = false, failed = true) }
            }
        }
    }
}
