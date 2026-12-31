package de.kleinabersmart.earloft.ui.playlists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.repository.LibraryRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistRepository
import de.kleinabersmart.earloft.core.data.smart.SmartPlaylistSpecJson
import de.kleinabersmart.earloft.core.download.DownloadEstimate
import de.kleinabersmart.earloft.core.download.DownloadRepository
import de.kleinabersmart.earloft.core.model.AgeMode
import de.kleinabersmart.earloft.core.model.Genre
import de.kleinabersmart.earloft.core.model.SmartMatchMode
import de.kleinabersmart.earloft.core.model.SmartPlaylistRule
import de.kleinabersmart.earloft.core.model.SmartPlaylistSort
import de.kleinabersmart.earloft.core.model.SmartPlaylistSpec
import de.kleinabersmart.earloft.core.model.SmartPlaylistSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/** What the editor holds: the name and the rules as they are being edited. */
data class SmartPlaylistDraft(val name: String = "", val spec: SmartPlaylistSpec = SmartPlaylistSpec()) {
    /** Saving needs a name and a rule or a limit (decision E5). */
    val canSave: Boolean get() = name.isNotBlank() && spec.isComplete
}

/** A starting point offered when creating one (concept 1.1); [label] is a string resource, also the name it suggests. */
enum class SmartPlaylistTemplate(val label: Int, val spec: SmartPlaylistSpec) {
    NOT_PLAYED(
        R.string.smart_template_not_played,
        SmartPlaylistSpec(
            rules = listOf(SmartPlaylistRule.LastPlayed(AgeMode.OLDER_THAN_DAYS, 90)),
            sort = SmartPlaylistSort.LAST_PLAYED_ASC,
            limit = 100,
        ),
    ),
    NEVER_PLAYED(
        R.string.smart_template_never_played,
        SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(null, 0)), sort = SmartPlaylistSort.ADDED_DESC, limit = 100),
    ),
    NEW(
        R.string.smart_template_new,
        SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.DateAdded(AgeMode.WITHIN_DAYS, 30)), sort = SmartPlaylistSort.ADDED_DESC),
    ),
    MOST_PLAYED(
        R.string.smart_template_most_played,
        SmartPlaylistSpec(rules = listOf(SmartPlaylistRule.PlayCount(3, null)), sort = SmartPlaylistSort.MOST_PLAYED, limit = 50),
    ),
}

/** An artist to choose for a rule: shown as [name], stored as [key] (`artists.normName`). */
data class ArtistChoice(val name: String, val key: String)

/**
 * Editor of a dynamic playlist; [smartPlaylistId] `null` creates a new one. The draft survives rotation and process death; the
 * preview counts the songs 150 ms after the last change (concept 1.4).
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel(assistedFactory = SmartPlaylistEditorViewModel.Factory::class)
class SmartPlaylistEditorViewModel @AssistedInject constructor(
    @Assisted private val smartPlaylistId: Long?,
    private val repository: SmartPlaylistRepository,
    libraryRepository: LibraryRepository,
    private val downloadRepository: DownloadRepository,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val isNew: Boolean get() = smartPlaylistId == null

    private val _draft = MutableStateFlow(savedStateHandle.get<String>(DRAFT_SPEC)?.let { json ->
        SmartPlaylistSpecJson.decode(json)?.let { SmartPlaylistDraft(savedStateHandle[DRAFT_NAME] ?: "", it) }
    })

    /** `null` while the saved playlist is loading. */
    val draft: StateFlow<SmartPlaylistDraft?> = _draft.asStateFlow()

    /** The state it was opened with, for asking before discarding changes. */
    private val _original = MutableStateFlow<SmartPlaylistDraft?>(savedStateHandle.get<String>(ORIGINAL_SPEC)?.let { json ->
        SmartPlaylistSpecJson.decode(json)?.let { SmartPlaylistDraft(savedStateHandle[ORIGINAL_NAME] ?: "", it) }
    })
    val original: StateFlow<SmartPlaylistDraft?> = _original.asStateFlow()

    /** The playlist was deleted meanwhile (another device restored, or deleted on the tablet's other pane). */
    private val _missing = MutableStateFlow(false)
    val missing: StateFlow<Boolean> = _missing.asStateFlow()

    /** Saving has started; it stays so, as the page leaves afterwards (a second tap, also during the exit animation, does nothing). */
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    private val _keepConfirmation = MutableStateFlow<DownloadEstimate?>(null)

    /** Set while saving asks first ([save]): what the playlist kept up to date downloads without its limit. */
    val keepConfirmation: StateFlow<DownloadEstimate?> = _keepConfirmation.asStateFlow()

    /**
     * Songs and duration of the draft right now; `null` while counting or without a rule. Counted again when the servers that can
     * play change and after a sync, like the list of playlists ([SmartPlaylistRepository.recounts]).
     */
    val preview: StateFlow<SmartPlaylistSummary?> = combine(
        _draft.filterNotNull().map { it.spec }.distinctUntilChanged().debounce(PREVIEW_DELAY_MS.milliseconds),
        repository.recounts(),
        ::Pair,
    )
        .mapLatest { (spec, recount) -> if (spec.isComplete) repository.summary(spec, recount.reachable) else null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Songs of some servers can't play right now and aren't counted ([preview]). */
    val restricted: StateFlow<Boolean> = repository.restricted()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** For the genre rule; only loaded while its dialog is open. */
    val genres: StateFlow<List<Genre>?> = libraryRepository.genres()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** For the artist rule; only loaded while its dialog is open. */
    val artists: StateFlow<List<ArtistChoice>?> = libraryRepository.artists()
        .map { list -> list.map { ArtistChoice(it.name, repository.artistKey(it.name)) }.distinctBy { it.key } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        if (_draft.value == null) {
            viewModelScope.launch {
                val loaded = if (smartPlaylistId == null) {
                    SmartPlaylistDraft()
                } else {
                    repository.get(smartPlaylistId)?.let { SmartPlaylistDraft(it.name, it.spec) }
                }
                if (loaded == null) {
                    _missing.value = true
                } else {
                    setOriginal(loaded)
                    set(loaded)
                }
            }
        }
    }

    fun setName(name: String) = edit { it.copy(name = name) }

    fun setMatchMode(mode: SmartMatchMode) = editSpec { it.copy(matchMode = mode) }

    fun setSort(sort: SmartPlaylistSort) = editSpec { it.copy(sort = sort) }

    fun setLimit(limit: Int?) = editSpec { it.copy(limit = limit) }

    /** Replaces the rule at [index]; adds it with `null`. */
    fun putRule(index: Int?, rule: SmartPlaylistRule) = editSpec { spec ->
        val rules = spec.rules.toMutableList()
        if (index == null || index !in rules.indices) rules += rule else rules[index] = rule
        spec.copy(rules = rules)
    }

    fun removeRule(index: Int) = editSpec { spec -> spec.copy(rules = spec.rules.filterIndexed { i, _ -> i != index }) }

    /** A template replaces the rules, order and limit; the name only if none was typed yet. */
    fun applyTemplate(template: SmartPlaylistTemplate, templateName: String) = edit { draft ->
        SmartPlaylistDraft(name = draft.name.ifBlank { templateName }, spec = template.spec)
    }

    /**
     * Saves and reports the playlist's ID ([onSaved]); in the app scope so leaving the page right away doesn't cancel it. A playlist
     * deleted meanwhile reports `null`. Without the limit it had, a playlist kept up to date can download the whole library: then
     * this only asks ([keepConfirmation]), like switching that on.
     */
    fun save(onSaved: (Long?) -> Unit) = save(ask = true, onSaved)

    /** The answer to [keepConfirmation]; without [keep] nothing is saved and the draft stays. */
    fun answerKeepConfirmation(keep: Boolean, onSaved: (Long?) -> Unit) {
        _keepConfirmation.value = null
        if (keep) save(ask = false, onSaved)
    }

    private fun save(ask: Boolean, onSaved: (Long?) -> Unit) {
        val draft = _draft.value?.takeIf { it.canSave } ?: return
        if (!_saving.compareAndSet(expect = false, update = true)) return
        applicationScope.launch(Dispatchers.Main.immediate) {
            val estimate = if (ask) downloadsWithoutLimit(draft.spec) else null
            if (estimate != null) {
                _keepConfirmation.value = estimate
                _saving.value = false
                return@launch
            }
            val id = if (smartPlaylistId == null) {
                repository.create(draft.name, draft.spec)
            } else {
                smartPlaylistId.takeIf { repository.update(it, draft.name, draft.spec) }
            }
            setOriginal(draft)
            onSaved(id)
        }
    }

    /** What saving [spec] downloads because the limit is gone from a playlist kept up to date; `null` if it isn't, or nothing is left. */
    private suspend fun downloadsWithoutLimit(spec: SmartPlaylistSpec): DownloadEstimate? {
        val saved = smartPlaylistId?.let { repository.get(it) } ?: return null
        if (!saved.keepDownloaded || saved.spec.limit == null || spec.limit != null || spec.hasUnknownRules) return null
        return repository.songIdsToDownload(spec)?.let { downloadRepository.estimate(it) }?.takeIf { it.songCount > 0 }
    }

    private fun edit(change: (SmartPlaylistDraft) -> SmartPlaylistDraft) {
        _draft.value?.let { set(change(it)) }
    }

    private fun editSpec(change: (SmartPlaylistSpec) -> SmartPlaylistSpec) = edit { it.copy(spec = change(it.spec)) }

    /**
     * Saved state first, the visible draft last: whoever sees the new draft and edits it at once can't have the saved state
     * overwritten afterwards with the older one (in unit tests the first load resumes on Room's thread).
     */
    private fun set(draft: SmartPlaylistDraft) {
        savedStateHandle[DRAFT_NAME] = draft.name
        savedStateHandle[DRAFT_SPEC] = SmartPlaylistSpecJson.encode(draft.spec)
        _draft.update { draft }
    }

    private fun setOriginal(draft: SmartPlaylistDraft) {
        savedStateHandle[ORIGINAL_NAME] = draft.name
        savedStateHandle[ORIGINAL_SPEC] = SmartPlaylistSpecJson.encode(draft.spec)
        _original.value = draft
    }

    @AssistedFactory
    interface Factory {
        fun create(smartPlaylistId: Long?): SmartPlaylistEditorViewModel
    }

    private companion object {
        const val DRAFT_NAME = "draftName"
        const val DRAFT_SPEC = "draftSpec"
        const val ORIGINAL_NAME = "originalName"
        const val ORIGINAL_SPEC = "originalSpec"
        const val PREVIEW_DELAY_MS = 150L
    }
}
