package com.amplayer.navidrome.ui.local

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.local.LocalScannerConfigStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
internal data class LocalScannerSettingsState(
    val config: LocalScannerConfig? = null,
    val isSaving: Boolean = false,
    val readError: String? = null,
    val saveError: String? = null,
) {
    val canRescan: Boolean get() = config != null && !isSaving && readError == null && saveError == null
}

@HiltViewModel
internal class LocalScannerSettingsViewModel internal constructor(
    private val configs: Flow<LocalScannerConfig>,
    private val persist: suspend ((LocalScannerConfig) -> LocalScannerConfig) -> Unit,
    private val settingsScope: CoroutineScope? = null,
    private val appContext: Context? = null,
) : ViewModel() {
    @Inject
    constructor(
        store: LocalScannerConfigStore,
        @ApplicationContext context: Context,
    ) : this(store.config, store::update, appContext = context)

    private val scope get() = settingsScope ?: viewModelScope
    private val _state = MutableStateFlow(LocalScannerSettingsState())
    val state = _state.asStateFlow()
    private var observeJob: Job? = null

    init {
        loadConfig()
    }

    fun loadConfig() {
        if (observeJob?.isActive == true) return
        _state.update { it.copy(readError = null) }
        observeJob = scope.launch {
            try {
                configs.collect { config -> _state.update { it.copy(config = config) } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val readErr = appContext?.getString(R.string.local_scanner_read_error)
                    ?: "Failed to load scanner rules. Please try again."
                _state.update { it.copy(config = null, readError = readErr) }
            }
        }
    }

    fun dismissSaveError() {
        _state.update { if (it.isSaving) it else it.copy(saveError = null) }
    }

    fun updateConfig(
        onSaved: () -> Unit = {},
        transform: (LocalScannerConfig) -> LocalScannerConfig,
    ) {
        val current = state.value
        if (current.config == null || current.isSaving) return
        _state.update { it.copy(isSaving = true, saveError = null) }
        scope.launch {
            var next: LocalScannerConfig? = null
            var committed: LocalScannerConfig? = null
            var error: String? = null
            try {
                persist { config -> transform(config).also { next = it } }
                committed = checkNotNull(next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = appContext?.getString(R.string.local_scanner_save_error)
                    ?: "Failed to save scanner rules. Please try again."
            } finally {
                // DataStore can return before our observer receives the committed rules.
                _state.update {
                    it.copy(
                        config = if (it.readError == null) committed ?: it.config else null,
                        isSaving = false,
                        saveError = error,
                    )
                }
            }
            if (committed != null) onSaved()
        }
    }

    fun reset(onSaved: () -> Unit) = updateConfig(onSaved) { LocalScannerConfig() }

    fun rescan(onRescan: () -> Unit) {
        if (state.value.canRescan) onRescan()
    }
}

/** Each editor changes one list, preserving other rules and the order of existing entries. */
internal enum class LocalScannerRuleList(
    val valuesOf: (LocalScannerConfig) -> List<String>,
    private val replace: (LocalScannerConfig, List<String>) -> LocalScannerConfig,
) {
    ARTISTS(LocalScannerConfig::artistSeparators, { config, values -> config.copy(artistSeparators = values) }),
    COMPOSERS(LocalScannerConfig::composerSeparators, { config, values -> config.copy(composerSeparators = values) }),
    GENRES(LocalScannerConfig::genreSeparators, { config, values -> config.copy(genreSeparators = values) }),
    UNSPLIT_ARTISTS(LocalScannerConfig::unsplitArtists, { config, values -> config.copy(unsplitArtists = values) });

    fun canAdd(config: LocalScannerConfig, input: String): Boolean = canEdit(config, null, input)

    fun canEdit(config: LocalScannerConfig, original: String?, input: String): Boolean {
        val values = valuesOf(config)
        val value = input.trim()
        return value.isNotEmpty() && input.none { it.isISOControl() } &&
            (original == null || original in values) &&
            values.none { it != original && it.equals(value, ignoreCase = true) }
    }

    fun add(config: LocalScannerConfig, input: String): LocalScannerConfig = edit(config, null, input)

    fun edit(config: LocalScannerConfig, original: String?, input: String): LocalScannerConfig {
        if (!canEdit(config, original, input)) return config
        val value = input.trim()
        val values = valuesOf(config)
        return replace(config, if (original == null) values + value else values.map { if (it == original) value else it })
    }

    fun remove(config: LocalScannerConfig, value: String): LocalScannerConfig =
        replace(config, valuesOf(config).filterNot { it == value })
}
