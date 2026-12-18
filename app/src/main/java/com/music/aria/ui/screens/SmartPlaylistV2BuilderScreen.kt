package com.music.aria.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.RowMoreButton
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.ui.components.ConfirmationAlert
import com.music.aria.ui.components.HeldContextMenu
import com.music.aria.ui.components.HeldItem
import com.music.aria.ui.components.LongPressOrigin
import com.music.aria.ui.components.NativeCompactMenuDivider
import com.music.aria.ui.components.NativeCompactMenuItem
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Job
import kotlin.random.Random
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.DiagnosticLevel
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalBrowseAssetRow
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.provider.opensubsonic.SharedPrefsOpenSubsonicAccountPersistence
import com.music.aria.data.listening.SavedSmartPlaylistV2Definition
import com.music.aria.data.listening.SavedCanonicalStaticPlaylist
import com.music.aria.data.listening.CanonicalStaticPlaylistRepository
import com.music.aria.ui.components.standaloneTopControlPadding
import com.music.aria.data.listening.SavedSmartPlaylistV2Filter
import com.music.aria.data.listening.SmartPlaylistV2FilterRepository
import com.music.aria.data.listening.applySavedFilterToDraft
import com.music.aria.data.listening.SavedFilterApplication
import com.music.aria.data.listening.validateSmartPlaylistDeletionAgainstFilters
import com.music.aria.data.listening.toPlaylistCopy
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.SavedSmartPlaylistDefinition
import com.music.aria.data.listening.SmartPlaylistDefinitionRepository
import com.music.aria.data.listening.toV2Copy
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.referencedPlaylistIds
import com.music.aria.data.listening.moveChild
import com.music.aria.data.listening.appendPlaylistReference
import com.music.aria.data.listening.allowedOperators
import com.music.aria.data.listening.isTextField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistV2DefinitionRepository
import com.music.aria.data.listening.SmartPlaylistV2Query
import com.music.aria.data.listening.SmartPlaylistV2Sort
import com.music.aria.data.listening.NEW_SMART_PLAYLIST_LIMIT
import com.music.aria.data.listening.selectsOnlineCatalog
import com.music.aria.data.listening.isUnfilteredOnlineCatalog
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalCollectionIntentPlanner
import com.music.aria.sharedui.resources.Res
import com.music.aria.sharedui.resources.smart_collection_batch_play
import com.music.aria.sharedui.resources.smart_collection_batch_queue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import java.util.UUID

/** Typing is debounced, but empty-query first load / switching the browse
 * tabs should never pay a fixed 160ms penalty. Cancellable LaunchedEffect
 * still discards obsolete searches as the user changes terms or source. */
internal fun normalPlaylistSearchDebounceMillis(query: String): Long =
    if (query.isBlank()) 0L else 160L

/** Only the Library-embedded creator needs an enlarged floating dialog radius. */
internal val playlistLibraryCreatorModalShape = RoundedCornerShape(32.dp)

internal val smartPlaylistRuleSaver = Saver<SmartPlaylistRule, String>(
    save = { Json.encodeToString(it) },
    restore = { encoded -> runCatching { Json.decodeFromString<SmartPlaylistRule>(encoded) }.getOrNull() },
)

private fun newSmartPlaylistSeed(): String = Random.nextInt(1, Int.MAX_VALUE).toString()

private fun newRule(): SmartPlaylistRule = SmartPlaylistRule.Comparison(
    SmartPlaylistRuleField.AUDIBLE_COMPLETIONS,
    SmartPlaylistRuleOperator.GREATER_OR_EQUAL,
    1.0,
)

/** The visual group editor needs a root container even for a single leaf/NOT. */
internal fun editableSmartPlaylistRuleRoot(rule: SmartPlaylistRule): SmartPlaylistRule {
    if (rule is SmartPlaylistRule.Group) return rule
    val wrapped = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(rule))
    // Do not corrupt an otherwise valid maximally nested saved filter by
    // inserting a ninth level. The original predicate remains intact.
    return if (runCatching { SmartPlaylistV2Query(wrapped) }.isSuccess) wrapped else rule
}

/** A reusable smart filter cannot mutate a canonical manual playlist in place. */
internal fun canApplySmartFilterToDraft(
    normalMode: Boolean,
    editingNormalId: String?,
): Boolean = !normalMode && editingNormalId == null

/** The native filter action picker should never advertise incompatible changes. */
internal fun savedFilterActionsForDraft(
    normalMode: Boolean,
    editingNormalId: String?,
): List<String> = buildList {
    if (canApplySmartFilterToDraft(normalMode, editingNormalId)) {
        add("Aplicar regras ao rascunho")
        add("Combinar com o rascunho (E)")
        add("Combinar com o rascunho (OU)")
    }
    add("Editar filtro")
    add("Criar playlist com este filtro")
    add("Excluir filtro")
}

/** Reuse identical action rows for the ⋯ popup and the lifted filter card. */
@Composable
internal fun SavedFilterMenuActions(
    options: List<String>,
    onChoose: (String) -> Unit,
) {
    options.forEach { option ->
        // Keep each action's composition identity stable if the available
        // commands change between smart and normal draft modes.
        androidx.compose.runtime.key(option) {
        val selectedOption = option
        val destructive = selectedOption == "Excluir filtro"
        if (destructive) NativeCompactMenuDivider()
        NativeCompactMenuItem(
            icon = when (option) {
                "Criar playlist com este filtro" ->
                    com.music.aria.ui.icons.PlaylistEditorIcons.Music
                "Excluir filtro" ->
                    com.music.aria.ui.icons.PlaylistEditorIcons.Delete
                "Combinar com o rascunho (E)",
                "Combinar com o rascunho (OU)" ->
                    com.music.aria.ui.icons.PlaylistEditorIcons.Link
                "Editar filtro" ->
                    com.music.aria.ui.icons.PlaylistEditorIcons.Edit
                else -> com.music.aria.ui.icons.PlaylistEditorIcons.Filters
            },
            label = when (option) {
                "Aplicar regras ao rascunho" -> "Aplicar regras"
                "Combinar com o rascunho (E)" -> "Combinar (E)"
                "Combinar com o rascunho (OU)" -> "Combinar (OU)"
                "Criar playlist com este filtro" -> "Criar playlist"
                else -> option
            },
            destructive = destructive,
            onClick = { onChoose(selectedOption) },
        )
        }
    }
}

/** A nested create flow must not inherit the parent Library edit intent. */
internal fun shouldOpenPlaylistAsEdit(
    initialPlaylistId: String?,
    initialNormalPlaylistId: String?,
    editorEpoch: Int,
    editingId: String?,
    editingNormalId: String?,
    editingFilterId: String?,
): Boolean = editingId != null || editingNormalId != null || editingFilterId != null ||
    (editorEpoch == 0 && (initialPlaylistId != null || initialNormalPlaylistId != null))

/** Switching editor contexts cannot silently discard an existing or populated draft. */
internal fun shouldConfirmReplacingDraft(
    editing: Boolean,
    name: String,
    description: String,
    coverUri: String?,
    selectedCount: Int,
    hasConfiguredRules: Boolean,
): Boolean = editing || name.isNotBlank() || description.isNotBlank() ||
    coverUri != null || selectedCount > 0 || hasConfiguredRules

/** Exporting a filter from a playlist must not close that playlist's draft. */
internal fun shouldClosePlaylistDraftAfterSavingFilter(
    editingFilterId: String?,
    creatingFilter: Boolean,
): Boolean = editingFilterId != null || creatingFilter

private enum class EditorDestination { CREATE_FILTER, EDIT_FILTER, CREATE_FROM_FILTER, EDIT_SMART, COPY_CLASSIC }
private data class PendingEditorNavigation(
    val id: String,
    val destination: EditorDestination,
)

private enum class SmartPlaylistManageTab { PLAYLISTS, FILTERS, CLASSIC }
private data class PendingSmartDeletion(val id: String, val name: String, val isFilter: Boolean)

internal data class V2DisplayRow(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long? = null,
    // Only a MediaAsset linked to this exact RecordingId and an active source.
    val localArtworkUri: String? = null,
    val remoteMediaAssetId: String? = null,
    val remoteArtworkRevision: String? = null,
    val onlineRatingId: String? = null,
)

/** Choose an exact rating rendition only if the current account has ONE
 * canonical MediaAsset. Never select a random album version or other account.
 * Artwork availability and local cover priority are irrelevant to this ID. */
internal fun playlistRemoteRatingAssetId(
    assets: List<CanonicalBrowseAssetRow>,
    activeProviderKey: String?,
): String? {
    if (activeProviderKey.isNullOrBlank()) return null
    return assets.asSequence()
        .filter { it.providerKey == activeProviderKey }
        .map { it.mediaAssetId }
        .distinct()
        .toList()
        .singleOrNull()
}

/**
 * Initial Android V2 editing surface. Legacy playlists remain available via
 * "Editor clássico" until their definitions have been migrated safely.
 */
@Composable
internal fun SmartPlaylistV2BuilderScreen(
    onBack: () -> Unit,
    initialPlaylistId: String? = null,
    initialNormalPlaylistId: String? = null,
    startOnNormalSongs: Boolean = false,
    embeddedInLibrary: Boolean = false,
    initialLibraryRecordingIds: List<String> = emptyList(),
    initialLibrarySource: String? = null,
    onLibraryNormalSaved: ((String) -> Unit)? = null,
    onClassic: () -> Unit,
    onSavedAction: ((String, CanonicalCollectionIntent) -> Unit)? = null,
    onPreviewAction: ((SmartPlaylistV2Query, String?, CanonicalCollectionIntent) -> Unit)? = null,
    normalOnlyCreation: Boolean = false,
) {
    val context = LocalContext.current.applicationContext
    val repo = remember(context) {
        SmartPlaylistV2DefinitionRepository(
            SmartPlaylistDefinitionDatabase.get(context).v2DefinitionDao(),
        )
    }
    val definitionDatabase = remember(context) { SmartPlaylistDefinitionDatabase.get(context) }
    val normalRepo = remember(definitionDatabase) {
        CanonicalStaticPlaylistRepository(definitionDatabase.staticPlaylistDao())
    }
    val filterRepo = remember(definitionDatabase, repo) {
        SmartPlaylistV2FilterRepository(
            definitionDatabase.v2FilterDao(),
            savedDefinitions = { repo.list() },
        )
    }
    val classicRepo = remember(context) {
        SmartPlaylistDefinitionRepository(
            SmartPlaylistDefinitionDatabase.get(context).definitionDao(),
        )
    }
    val catalogDatabase = remember(context) { CanonicalCatalogDatabase.get(context) }
    val listeningDatabase = remember(context) { ListeningEventDatabase.get(context) }
    val accountPersistence = remember(context) { SharedPrefsOpenSubsonicAccountPersistence(context) }
    val availableSourceKeys by produceState(
        initialValue = listOf(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER),
        key1 = accountPersistence,
    ) {
        accountPersistence.observe().collect {
            // Resolving configured servers can touch SharedPreferences and
            // Android Keystore. It must not delay the wizard's first frame.
            value = withContext(Dispatchers.IO) {
                canonicalAvailablePlaylistSourceKeys(context)
            }
        }
    }
    val catalog = remember(catalogDatabase) { catalogDatabase.catalogDao() }
    val evaluator = remember(context) { persistentSmartPlaylistPreview(context) }
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var coverUri by rememberSaveable { mutableStateOf<String?>(null) }
    var normalMode by rememberSaveable { mutableStateOf(
        initialPlaylistWizardNormalMode(normalOnlyCreation)
    ) }
    var editingNormalId by rememberSaveable { mutableStateOf<String?>(null) }
    var normalSearch by rememberSaveable { mutableStateOf("") }
    var normalSourceProviderKey by rememberSaveable {
        mutableStateOf(initialLibrarySource)
    }
    var normalSourceTouched by rememberSaveable {
        mutableStateOf(initialLibraryRecordingIds.isNotEmpty())
    }
    var normalBrowseType by rememberSaveable { mutableStateOf(CanonicalPlaylistBrowseType.TRACKS) }
    var normalBrowseGroup by remember { mutableStateOf<CanonicalPlaylistBrowseGroup?>(null) }
    var normalGroups by remember { mutableStateOf<List<CanonicalPlaylistBrowseGroup>>(emptyList()) }
    var normalRows by remember { mutableStateOf<List<V2DisplayRow>>(emptyList()) }
    // Initialized once from the selected canonical RecordingIds. The wizard
    // itself still handles all subsequent edits, reordering and source rules.
    var normalSelectedIds by rememberSaveable {
        mutableStateOf(initialLibraryRecordingIds.filter(String::isNotBlank).distinct())
    }
    var normalSelectedRows by remember { mutableStateOf<List<V2DisplayRow>>(emptyList()) }
    var normalLoading by remember { mutableStateOf(false) }
    var normalAddingAlbumId by remember { mutableStateOf<String?>(null) }
    // Only groups actually opened/selected are queried; no N+1 queries for
    // an entire artist catalog while scrolling.
    var normalGroupMembers by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    // A commit can finish just before recreation while its close callback
    // is cancelled. A retry of this draft must then write the same ID.
    var draftPlaylistId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var editingFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingFilter by rememberSaveable { mutableStateOf(false) }
    var exportedFilterId by remember { mutableStateOf<String?>(null) }
    var filterNotice by remember { mutableStateOf<String?>(null) }
    var pendingFilterReplacementId by remember { mutableStateOf<String?>(null) }
    var rule by rememberSaveable(stateSaver = smartPlaylistRuleSaver) { mutableStateOf<SmartPlaylistRule>(
        SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(newRule())),
    ) }
    // The AST needs one child; never treat this seed as a chosen rule.
    var hasConfiguredRules by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(SmartPlaylistV2Sort.RATING_DESC) }
    var limit by rememberSaveable { mutableStateOf(NEW_SMART_PLAYLIST_LIMIT.toString()) }
    var seed by rememberSaveable { mutableStateOf(newSmartPlaylistSeed()) }
    var loading by remember { mutableStateOf(false) }
    var previewLoading by remember { mutableStateOf(false) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewGeneration by remember { mutableStateOf(0) }
    var loadedInitialId by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                coverUri = uri.toString()
                error = null
            } catch (_: SecurityException) {
                error = "Não foi possível manter acesso à imagem escolhida. Tente outra imagem."
            }
        }
    }
    var preview by remember { mutableStateOf<List<V2DisplayRow>?>(null) }
    var previewQuery by remember { mutableStateOf<SmartPlaylistV2Query?>(null) }
    var savedFailure by remember { mutableStateOf(false) }
    var filtersFailure by remember { mutableStateOf(false) }
    var legacyFailure by remember { mutableStateOf(false) }
    var editorEpoch by rememberSaveable { mutableStateOf(0) }
    var showWizard by rememberSaveable { mutableStateOf(true) }
    var manageTab by remember { mutableStateOf(SmartPlaylistManageTab.FILTERS) }
    var pendingDeletion by remember { mutableStateOf<PendingSmartDeletion?>(null) }
    var heldSavedFilter by remember { mutableStateOf<SavedSmartPlaylistV2Filter?>(null) }
    var heldSavedFilterOrigin by remember { mutableStateOf<HeldItem?>(null) }
    var pendingEditorNavigation by remember { mutableStateOf<PendingEditorNavigation?>(null) }
    // Selecting a different library section starts at its own heading,
    // instead of inheriting the prior tab's last LazyColumn scroll index.
    val manageListState = remember(manageTab) { LazyListState() }
    val saved by produceState(initialValue = emptyList<SavedSmartPlaylistV2Definition>(), key1 = repo) {
        try {
            repo.observe().collect { value = it; savedFailure = false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            savedFailure = true
        }
    }

    val savedFilters by produceState(
        initialValue = emptyList<SavedSmartPlaylistV2Filter>(), key1 = filterRepo,
    ) {
        try {
            filterRepo.observe().collect { value = it; filtersFailure = false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            filtersFailure = true
        }
    }

    val legacySaved by produceState(initialValue = emptyList<SavedSmartPlaylistDefinition>(), key1 = classicRepo) {
        try {
            classicRepo.observe().collect { value = it; legacyFailure = false }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            legacyFailure = true
        }
    }

    fun clearPreview() {
        previewGeneration++
        previewJob?.cancel()
        previewJob = null
        previewLoading = false
        preview = null
        previewQuery = null
    }
    fun reset() {
        editorEpoch++
        draftPlaylistId = UUID.randomUUID().toString()
        loading = false
        editingId = null
        editingFilterId = null
        creatingFilter = false
        exportedFilterId = null
        filterNotice = null
        pendingFilterReplacementId = null
        editingNormalId = null
        normalMode = false
        normalSearch = ""
        normalSourceProviderKey = null
        normalSourceTouched = false
        normalBrowseType = CanonicalPlaylistBrowseType.TRACKS
        normalBrowseGroup = null
        normalGroups = emptyList()
        normalRows = emptyList()
        normalSelectedIds = emptyList()
        normalSelectedRows = emptyList()
        name = ""
        description = ""
        coverUri = null
        rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(newRule()))
        hasConfiguredRules = false
        sort = SmartPlaylistV2Sort.RATING_DESC
        limit = NEW_SMART_PLAYLIST_LIMIT.toString()
        seed = newSmartPlaylistSeed()
        clearPreview()
        error = null
    }

    fun openEditorDestination(target: PendingEditorNavigation) {
        when (target.destination) {
            EditorDestination.CREATE_FILTER -> {
                reset()
                creatingFilter = true
            }
            EditorDestination.EDIT_FILTER -> {
                val filter = savedFilters.firstOrNull { it.id == target.id }
                if (filter == null) {
                    error = "Filtro não encontrado. Atualize a lista de filtros."
                    return
                }
                reset()
                editingFilterId = filter.id
                name = filter.name
                rule = editableSmartPlaylistRuleRoot(filter.rules)
                hasConfiguredRules = true
            }
            EditorDestination.CREATE_FROM_FILTER -> {
                val filter = savedFilters.firstOrNull { it.id == target.id }
                if (filter == null) {
                    error = "Filtro não encontrado. Atualize a lista de filtros."
                    return
                }
                val copy = filter.toPlaylistCopy(UUID.randomUUID().toString(), filter.name)
                reset()
                name = copy.name
                rule = editableSmartPlaylistRuleRoot(copy.query.rules)
                hasConfiguredRules = true
                sort = copy.query.sort
                limit = copy.query.limit.toString()
                seed = copy.query.randomSeed.toString()
            }
            EditorDestination.EDIT_SMART -> {
                val item = saved.firstOrNull { it.id == target.id }
                if (item == null) {
                    error = "Playlist inteligente não encontrada."
                    return
                }
                // Clear any canonical normal playlist mode before opening a V2 definition.
                reset()
                editingId = item.id
                name = item.name
                description = item.description
                coverUri = item.coverUri
                rule = editableSmartPlaylistRuleRoot(item.query.rules)
                hasConfiguredRules = true
                sort = item.query.sort
                limit = item.query.limit.toString()
                seed = item.query.randomSeed.toString()
            }
            EditorDestination.COPY_CLASSIC -> {
                val original = legacySaved.firstOrNull { it.id == target.id }
                if (original == null) {
                    error = "Playlist clássica não encontrada."
                    return
                }
                val copy = original.toV2Copy(UUID.randomUUID().toString())
                reset()
                // A new copy is a creation, not an edit of a non-existent ID.
                name = copy.name
                description = copy.description
                rule = editableSmartPlaylistRuleRoot(copy.query.rules)
                hasConfiguredRules = true
                sort = copy.query.sort
                limit = copy.query.limit.toString()
                seed = copy.query.randomSeed.toString()
            }
        }
        showWizard = true
    }

    fun requestEditorDestination(target: PendingEditorNavigation) {
        if (shouldConfirmReplacingDraft(
            editing = shouldOpenPlaylistAsEdit(
                initialPlaylistId, initialNormalPlaylistId, editorEpoch,
                editingId, editingNormalId, editingFilterId,
            ),
            name = name,
            description = description,
            coverUri = coverUri,
            selectedCount = normalSelectedIds.size,
            hasConfiguredRules = hasConfiguredRules,
        )) {
            pendingEditorNavigation = target
        } else {
            openEditorDestination(target)
        }
    }

    /** Only a valid smart draft may receive a copied, immutable filter tree. */
    fun applyManagerFilter(
        filter: SavedSmartPlaylistV2Filter,
        application: SavedFilterApplication,
    ) {
        val diagnosticMeta = mapOf(
            "mode" to application.name.lowercase(),
            "configured" to hasConfiguredRules.toString(),
            "existingRuleLeaves" to smartRuleLeafCount(rule).toString(),
            "filterRuleLeaves" to smartRuleLeafCount(filter.rules).toString(),
        )
        if (!canApplySmartFilterToDraft(normalMode, editingNormalId)) {
            Diagnostics.event(DiagnosticCategory.UI, "smart_filter_apply_rejected",
                level = DiagnosticLevel.WARN, metadata = diagnosticMeta)
            error = "Filtros inteligentes não podem alterar playlists normais."
            return
        }
        try {
            val updated = applySavedFilterToDraft(
                rule, hasConfiguredRules, filter, application,
            )
            rule = editableSmartPlaylistRuleRoot(updated)
            hasConfiguredRules = true
            preview = null
            previewQuery = null
            filterNotice = null
            error = null
            showWizard = true
            Diagnostics.event(DiagnosticCategory.UI, "smart_filter_apply_success",
                metadata = diagnosticMeta + ("resultRuleLeaves" to
                    smartRuleLeafCount(updated).toString()))
        } catch (_: IllegalArgumentException) {
            Diagnostics.event(DiagnosticCategory.UI, "smart_filter_apply_invalid",
                level = DiagnosticLevel.WARN, metadata = diagnosticMeta)
            error = "As regras combinadas excedem os limites do motor."
        }
    }

    val chooseSavedFilterAction: (SavedSmartPlaylistV2Filter, String) -> Unit = { filter, option ->
        when (option) {
            "Editar filtro" ->
                requestEditorDestination(PendingEditorNavigation(
                    filter.id, EditorDestination.EDIT_FILTER,
                ))
            "Aplicar regras ao rascunho" -> {
                if (hasConfiguredRules && rule != filter.rules)
                    pendingFilterReplacementId = filter.id
                else applyManagerFilter(filter, SavedFilterApplication.REPLACE)
            }
            "Combinar com o rascunho (E)" ->
                applyManagerFilter(filter, SavedFilterApplication.ALL)
            "Combinar com o rascunho (OU)" ->
                applyManagerFilter(filter, SavedFilterApplication.ANY)
            "Criar playlist com este filtro" ->
                requestEditorDestination(PendingEditorNavigation(
                    filter.id, EditorDestination.CREATE_FROM_FILTER,
                ))
            "Excluir filtro" ->
                pendingDeletion = PendingSmartDeletion(filter.id, filter.name, true)
        }
    }

    // Opening a saved card from the Library edits exactly that definition.
    // This does not infer an ID from its visible name or create a duplicate.
    LaunchedEffect(initialPlaylistId, repo) {
        val id = initialPlaylistId ?: return@LaunchedEffect
        if (loadedInitialId == id) return@LaunchedEffect
        val item = try {
            withContext(Dispatchers.IO) {
                repo.list().firstOrNull { it.id == id }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível ler esta playlist; nenhum dado foi alterado."
            return@LaunchedEffect
        }
        if (item == null) {
            error = "Playlist não encontrada na biblioteca local."
            return@LaunchedEffect
        }
        loadedInitialId = id
        editorEpoch++
        editingId = item.id
        editingFilterId = null
        name = item.name
        description = item.description
        coverUri = item.coverUri
        rule = editableSmartPlaylistRuleRoot(item.query.rules)
        hasConfiguredRules = true
        sort = item.query.sort
        limit = item.query.limit.toString()
        seed = item.query.randomSeed.toString()
        preview = null
        previewQuery = null
        error = null
        showWizard = true
    }

    // Editing a normal playlist never converts its members into legacy Song/videoId.
    // Switching between Normal and Smart on a fresh draft preserves the name.
    LaunchedEffect(initialNormalPlaylistId, normalRepo) {
        val id = initialNormalPlaylistId ?: return@LaunchedEffect
        if (loadedInitialId == id) return@LaunchedEffect
        val item = try {
            withContext(Dispatchers.IO) { normalRepo.list().firstOrNull { it.id == id } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível ler a playlist normal."
            return@LaunchedEffect
        }
        if (item == null) {
            error = "Playlist normal indisponível."
            return@LaunchedEffect
        }
        loadedInitialId = id
        editorEpoch++
        editingNormalId = item.id
        normalMode = true
        name = item.name
        description = item.description
        coverUri = item.coverUri
        normalSelectedIds = item.recordingIds
        normalSourceProviderKey = item.sourceProviderKey
        normalSourceTouched = true // preserve persisted All even if its server disconnects
        normalSearch = ""
        normalBrowseType = CanonicalPlaylistBrowseType.TRACKS
        normalBrowseGroup = null
        error = null
        showWizard = true
    }

    LaunchedEffect(normalMode, normalSearch, normalBrowseType, normalBrowseGroup, normalSourceProviderKey) {
        if (!normalMode) return@LaunchedEffect
        normalLoading = true
        try {
            // Typing needs a debounce; first entry and empty-query tab
            // switches do not. Those should query Room immediately.
            val debounceMillis = normalPlaylistSearchDebounceMillis(normalSearch)
            if (debounceMillis > 0L) delay(debounceMillis)
            if (normalBrowseGroup != null &&
                normalBrowseType == CanonicalPlaylistBrowseType.ALBUMS) {
                normalRows = canonicalNormalPlaylistGroupTracks(
                    context, normalBrowseGroup!!, normalSourceProviderKey)
                normalGroupMembers = normalGroupMembers + (
                    normalBrowseGroup!!.id to normalRows.map { it.id }
                )
                // Keep the album list in place: expanded tracks are nested
                // under their album rather than replacing the entire page.
            } else if (normalBrowseType == CanonicalPlaylistBrowseType.TRACKS) {
                normalRows = canonicalNormalPlaylistSearch(
                    context, normalSearch, normalSourceProviderKey)
                normalGroups = emptyList()
            } else {
                normalGroups = canonicalNormalPlaylistBrowseGroups(
                    context, normalSearch, normalBrowseType, normalSourceProviderKey)
                normalRows = emptyList()
            }
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            normalRows = emptyList()
            normalGroups = emptyList()
            error = "Não foi possível consultar as músicas das fontes disponíveis."
        } finally {
            normalLoading = false
        }
    }
    LaunchedEffect(normalMode, normalSelectedIds, normalSourceProviderKey) {
        if (!normalMode) return@LaunchedEffect
        try {
            normalSelectedRows = canonicalNormalPlaylistSelectedRows(
                context, normalSelectedIds, normalSourceProviderKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar a revisão das músicas escolhidas."
        }
    }

    fun query() = smartPlaylistWizardQuery(
        rule, hasConfiguredRules, sort,
        limit.toIntOrNull() ?: throw IllegalArgumentException("Limite inválido"),
        seed.toIntOrNull() ?: throw IllegalArgumentException("Semente inválida"),
    )

    suspend fun loadPreviewRows(
        parsed: SmartPlaylistV2Query,
        ownerId: String? = editingId,
        allowRatingDiscovery: Boolean = true,
    ): List<V2DisplayRow> = withContext(Dispatchers.IO) {
            if (parsed.rules.selectsOnlineCatalog()) return@withContext previewAmsSmartPlaylist(
                context, parsed, allowRatingDiscovery = allowRatingDiscovery,
            ).map(AmsSmartPlaylistRow::displayRow)
            val matched = evaluator.preview(parsed, ownerId)
            val ids = matched.map { it.recordingId }
            val accountId = SharedPrefsOpenSubsonicAccountPersistence(
                context.applicationContext,
            ).read()?.accountId
            val providerKeys = listOfNotNull(
                CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER,
                accountId?.let { "opensubsonic:$it" },
            )
            val known = ids.chunked(400)
                .flatMap { catalog.recordingsByIds(it) }
                .associateBy { it.id }
            // Lookup stays bounded to IDs selected by the existing evaluator.
            // No title/artist heuristic and no whole-library artwork scan.
            // Rating identity is independent of artwork availability. Keep
            // assets without a cover so a Navidrome rating cannot disappear.
            val assets = ids.chunked(400).flatMap {
                catalog.browseAssetsForRecordingIds(providerKeys, it)
            }.groupBy { it.recordingId }
            matched.mapNotNull { item ->
                val info = known[item.recordingId] ?: return@mapNotNull null
                val linked = assets[item.recordingId].orEmpty()
                val local = linked.firstOrNull {
                    it.providerKey == CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER &&
                        (it.artworkUri?.startsWith("content://") == true ||
                         it.artworkUri?.startsWith("file://") == true ||
                         it.artworkUri?.startsWith("https://") == true)
                }
                val activeRemoteProvider = accountId?.let { "opensubsonic:$it" }
                val remote = linked.firstOrNull {
                    it.providerKey == activeRemoteProvider && !it.artworkUri.isNullOrBlank()
                }
                V2DisplayRow(
                    id = info.id,
                    title = info.title,
                    artist = info.artistDisplay,
                    localArtworkUri = local?.artworkUri,
                    remoteMediaAssetId = playlistRemoteRatingAssetId(linked, activeRemoteProvider),
                    remoteArtworkRevision = if (local == null) remote?.artworkUri else null,
                )
            }
        }

    // Preview observation is active only while the app is STARTED. Compose
    // effects may outlive an Android onStop, so scope both account watching and
    // age ticks to ProcessLifecycleOwner rather than relying on composition.
    var lastReferenceSnapshot by remember { mutableStateOf<List<SavedSmartPlaylistV2Definition>?>(null) }
    LaunchedEffect(editorEpoch, previewQuery, catalogDatabase, listeningDatabase, accountPersistence, saved) {
        val active = previewQuery ?: return@LaunchedEffect
        // A source-only review is a sampled result. Rating invalidation or
        // backgrounding must not start the provider sampler again.
        if (active.rules.isUnfilteredOnlineCatalog()) return@LaunchedEffect
        if (active.rules.selectsOnlineCatalog()) {
            var initial = true
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                amsSmartPlaylistEvidenceChanges(listeningDatabase).collectLatest {
                    if (initial) {
                        initial = false
                        return@collectLatest
                    }
                    try {
                        val rows = loadPreviewRows(active, allowRatingDiscovery = false)
                        if (previewQuery == active) { preview = rows; error = null }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (previewQuery == active) {
                            preview = null
                            error = (failure as? AmsSmartPlaylistUnavailableException)?.reason
                                ?.let(::amsSmartPlaylistUnavailableText)
                                ?: "Não foi possível atualizar a prévia do catálogo."
                        }
                    }
                }
            }
            return@LaunchedEffect
        }
        val referencesChanged = lastReferenceSnapshot != null &&
            lastReferenceSnapshot != saved && active.rules.referencedPlaylistIds().isNotEmpty()
        lastReferenceSnapshot = saved
        if (referencesChanged) {
            try {
                val refreshed = loadPreviewRows(active)
                if (previewQuery == active) { preview = refreshed; error = null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (previewQuery == active) {
                    preview = null
                    error = "A playlist referenciada mudou ou ficou indisponível."
                }
            }
        }
        var firstForegroundActivation = true
        ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Account changes or a relative-day boundary while the app was
            // stopped are not emitted by a fresh subscription; refresh once on
            // every foreground RESUME, but not immediately after manual Preview.
            if (firstForegroundActivation) {
                firstForegroundActivation = false
            } else {
                try {
                    val rows = loadPreviewRows(active)
                    if (previewQuery == active) {
                        preview = rows
                        error = null
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (previewQuery == active) {
                        preview = null
                        error = "Não foi possível atualizar a prévia ao voltar ao app."
                    }
                }
            }
            merge(
                smartPlaylistEvidenceChanges(catalogDatabase, listeningDatabase)
                    .drop(1), // Room emits an initial snapshot on each subscription.
                smartPlaylistAccountChanges(accountPersistence.observe()),
                smartPlaylistReferenceDefinitionChanges(definitionDatabase).drop(1),
                smartPlaylistRelativeAgeChanges(active, references = saved),
            ).collectLatest {
                try {
                    val rows = loadPreviewRows(active)
                    if (previewQuery == active) {
                        preview = rows
                        error = null
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (previewQuery == active) {
                        preview = null
                        error = "A biblioteca mudou. Não foi possível atualizar a prévia."
                    }
                }
            }
        }
    }


    fun loadPreview() {
        if (previewLoading || loading) return
        val parsed = runCatching { query() }.getOrNull() ?: return
        val owner = editingId
        val epoch = editorEpoch
        val generation = ++previewGeneration
        fun current() = editorEpoch == epoch && previewGeneration == generation &&
            runCatching { query() }.getOrNull() == parsed
        previewLoading = true
        previewJob = scope.launch {
            try {
                val rows = loadPreviewRows(parsed, owner)
                if (current()) { preview = rows; previewQuery = parsed; error = null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (current()) {
                    preview = null
                    previewQuery = null
                    error = if (failure is AmsSmartPlaylistUnavailableException)
                        amsSmartPlaylistUnavailableText(failure.reason)
                    else "Não foi possível avaliar a playlist; verifique regras e fontes."
                }
            } finally {
                if (editorEpoch == epoch && previewGeneration == generation) {
                    previewLoading = false
                    previewJob = null
                }
            }
        }
    }

    // The native wizard is reused in both contexts. From a Library
    // selection its *same* editor is presented as a large modal card, leaving
    // the originating tracks/selected draft mounted underneath it.
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // The editor has its own Android Dialog window. Starting its content
        // at alpha 0 used to create a blank/black intermediate frame even
        // though the Activity had already committed the creator route.
        // Start nearly opaque, then settle like the page host.
        val reduceCreatorMotion = com.music.aria.ui.LocalReduceAnimations.current
        val dialogEntrance = remember { Animatable(
            com.music.aria.ui.components.PAGE_ENTRY_MIN_ALPHA,
        ) }
        LaunchedEffect(reduceCreatorMotion) {
            if (reduceCreatorMotion) dialogEntrance.snapTo(1f)
            else dialogEntrance.animateTo(1f, tween(150, easing = LinearEasing))
        }
        // Haze only samples within this Dialog, never the Activity beneath.
        val savedFilterHaze = remember { HazeState() }
        Box(
            modifier = if (embeddedInLibrary) Modifier
                .fillMaxWidth(0.95f).fillMaxHeight(0.90f)
                .clip(playlistLibraryCreatorModalShape)
                .background(MaterialTheme.colorScheme.background)
                .graphicsLayer { alpha = dialogEntrance.value }
            else Modifier.fillMaxSize().graphicsLayer { alpha = dialogEntrance.value },
        ) {
        if (showWizard) {
            androidx.compose.runtime.key(editorEpoch) {
                SmartPlaylistV2WizardUi(
                    name = name,
                    rule = rule,
                    hasConfiguredRules = hasConfiguredRules,
                    sort = sort,
                    limit = limit,
                    seed = seed,
                    preview = preview,
                    currentPreviewQuery = previewQuery,
                    loading = loading,
                    previewLoading = previewLoading,
                    error = error,
                    editingId = editingId,
                    editingFilterId = editingFilterId,
                    openingAsEdit = creatingFilter || shouldOpenPlaylistAsEdit(
                        initialPlaylistId, initialNormalPlaylistId, editorEpoch,
                        editingId, editingNormalId, editingFilterId,
                    ),
                    creatingFilter = creatingFilter,
                    filterNotice = filterNotice,
                    hasExportedFilter = exportedFilterId != null,
                    startOnNormalSongs = startOnNormalSongs,
                    normalOnlyCreation = normalOnlyCreation,
                    embeddedInLibrary = embeddedInLibrary,
                    savedDefinitions = saved.filterNot { it.id == editingId },
                    onNameChange = { name = it; filterNotice = null },
                    description = description,
                    onDescriptionChange = { description = it },
                    coverUri = coverUri,
                    onChooseCover = { coverPicker.launch(arrayOf("image/*")) },
                    onClearCover = { coverUri = null },
                    onRuleChange = {
                        rule = it
                        hasConfiguredRules = true
                        filterNotice = null
                        clearPreview()
                        error = null
                    },
                    onClearRules = {
                        val scopeOnly = smartRuleWithGlobalSource(rule, smartRuleGlobalSource(rule), false)
                        rule = editableSmartPlaylistRuleRoot(scopeOnly ?: SmartPlaylistRule.Group(
                            SmartPlaylistRuleJoin.ALL, listOf(newRule()),
                        ))
                        hasConfiguredRules = scopeOnly != null
                        filterNotice = null
                        clearPreview()
                        error = null
                    },
                    onSortChange = { sort = it; clearPreview() },
                    onLimitChange = { limit = it; clearPreview() },
                    onSeedChange = { seed = it; clearPreview() },
                    onPreview = ::loadPreview,
                    onSave = {
                        if (!loading) {
                            val parsed = runCatching { query() }.getOrNull()
                            if (parsed != null) {
                                val epoch = editorEpoch
                                val definition = SavedSmartPlaylistV2Definition(
                                    editingId ?: draftPlaylistId, name, parsed,
                                    description = description.trim(), coverUri = coverUri,
                                )
                                loading = true
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { repo.save(definition) }
                                        if (editorEpoch == epoch) {
                                            if (previewQuery == parsed) {
                                                preview?.let { AmsSavedPlaylistCover.remember(definition, it) }
                                            }
                                            onBack()
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        if (editorEpoch == epoch) {
                                            error = "Não foi possível salvar. Verifique as condições e referências."
                                        }
                                    } finally {
                                        if (editorEpoch == epoch) loading = false
                                    }
                                }
                            }
                        }
                    },
                    normalMode = normalMode,
                    editingNormalId = editingNormalId,
                    normalRows = normalRows,
                    normalSelectedRows = normalSelectedRows,
                    normalSelectedIds = normalSelectedIds,
                    normalSearch = normalSearch,
                    normalLoading = normalLoading,
                    normalAddingAlbumId = normalAddingAlbumId,
                    normalGroupMembers = normalGroupMembers,
                    normalSourceProviderKey = normalSourceProviderKey,
                    availableSourceKeys = availableSourceKeys,
                    onNormalSourceChange = {
                        normalSourceProviderKey = it
                        normalGroupMembers = emptyMap()
                        normalBrowseGroup = null
                        normalSourceTouched = true
                    },
                    onSmartSourceChange = { chosen ->
                        val scoped = smartRuleWithGlobalSource(rule, chosen, hasConfiguredRules)
                        if (scoped == null) {
                            rule = SmartPlaylistRule.Group(
                                SmartPlaylistRuleJoin.ALL, listOf(newRule()),
                            )
                            hasConfiguredRules = false
                        } else {
                            rule = editableSmartPlaylistRuleRoot(scoped)
                            hasConfiguredRules = true
                        }
                        clearPreview()
                        error = null
                    },
                    normalBrowseType = normalBrowseType,
                    normalBrowseGroup = normalBrowseGroup,
                    normalGroups = normalGroups,
                    onNormalBrowseTypeChange = { type ->
                        normalBrowseType = type
                        normalBrowseGroup = null
                        normalRows = emptyList()
                        normalGroupMembers = emptyMap()
                        normalSearch = ""
                    },
                    onNormalBrowseGroupChange = { group -> normalBrowseGroup = group },
                    onNormalModeChange = { selected ->
                        if (playlistWizardAllowsSmartCreation(normalOnlyCreation) || selected) {
                            if (selected && !normalMode && !normalSourceTouched &&
                                editingNormalId == null && normalSelectedIds.isEmpty()
                            ) {
                                normalSourceProviderKey =
                                    defaultCanonicalNormalPlaylistSource(availableSourceKeys)
                                normalSourceTouched = true
                            }
                            normalMode = selected
                        }
                    },
                    onNormalSearchChange = { normalSearch = it },
                    onToggleNormalTrack = { id ->
                        normalSelectedIds = toggleCanonicalStaticMember(normalSelectedIds, id)
                    },
                    onAddNormalAlbum = { group ->
                        if (normalAddingAlbumId == null) {
                            normalAddingAlbumId = group.id
                            scope.launch {
                                try {
                                    val members = canonicalNormalPlaylistGroupTracks(
                                        context, group, normalSourceProviderKey,
                                    ).map { it.id }
                                    normalGroupMembers = normalGroupMembers + (group.id to members)
                                    normalSelectedIds = toggleCanonicalGroupMembers(
                                        members, normalSelectedIds,
                                    )
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Não foi possível selecionar este álbum."
                                } finally { normalAddingAlbumId = null }
                            }
                        }
                    },
                    onAddNormalArtist = { group ->
                        if (normalAddingAlbumId == null) {
                            normalAddingAlbumId = group.id
                            scope.launch {
                                try {
                                    val members = canonicalNormalPlaylistGroupTracks(
                                        context, group, normalSourceProviderKey,
                                    ).map { it.id }
                                    normalGroupMembers = normalGroupMembers + (group.id to members)
                                    normalSelectedIds = toggleCanonicalGroupMembers(
                                        members, normalSelectedIds,
                                    )
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Não foi possível selecionar este artista."
                                } finally { normalAddingAlbumId = null }
                            }
                        }
                    },
                    onMoveNormalTrack = { id, towardStart ->
                        normalSelectedIds = moveCanonicalStaticMember(normalSelectedIds, id, towardStart)
                    },
                    onDeleteNormal = {
                        val id = editingNormalId
                        if (id != null && !loading) {
                            loading = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { normalRepo.remove(id) }
                                    reset()
                                    onBack()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Não foi possível excluir a playlist normal."
                                } finally { loading = false }
                            }
                        }
                    },
                    onDeleteSmart = {
                        val id = editingId
                        if (id != null && !loading) {
                            loading = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        validateSmartPlaylistDeletionAgainstFilters(
                                            id, filterRepo.list(),
                                        )
                                        repo.remove(id)
                                    }
                                    reset()
                                    onBack()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Não foi possível excluir: outra playlist ou filtro pode depender desta."
                                } finally {
                                    loading = false
                                }
                            }
                        }
                    },
                    onSaveNormal = {
                        if (!loading) {
                            loading = true
                            scope.launch {
                                try {
                                    val id = editingNormalId ?: UUID.randomUUID().toString()
                                    val sourceValid = withContext(Dispatchers.IO) {
                                        // Revalidate the same RecordingIds when a
                                        // Library-launched wizard saves. Switching
                                        // source inside the wizard cannot silently
                                        // persist songs absent from that provider.
                                        val valid = if (embeddedInLibrary &&
                                            normalSelectedIds.isNotEmpty()) {
                                            val currentSources = canonicalAvailablePlaylistSourceKeys(
                                                context.applicationContext,
                                            )
                                            val keys = normalSourceProviderKey?.let { key ->
                                                currentSources.filter { it == key }
                                            } ?: currentSources
                                            val eligible = if (keys.isEmpty()) emptySet() else
                                                normalSelectedIds.distinct().chunked(300)
                                                    .flatMap { ids ->
                                                        catalog.browseAssetsForRecordingIds(keys, ids)
                                                    }.mapTo(HashSet()) { it.recordingId }
                                            canonicalNativeWizardSourceEligible(
                                                normalSelectedIds, eligible,
                                            )
                                        } else true
                                        if (valid) {
                                            normalRepo.save(SavedCanonicalStaticPlaylist(
                                                id = id, name = name, recordingIds = normalSelectedIds,
                                                sourceProviderKey = normalSourceProviderKey,
                                                description = description.trim(),
                                                coverUri = coverUri,
                                            ))
                                        }
                                        valid
                                    }
                                    if (!sourceValid) {
                                        error = "Algumas faixas não pertencem à fonte escolhida. Revise antes de salvar."
                                        return@launch
                                    }
                                    // Return to the Library's still-mounted
                                    // selection when the modal save succeeds.
                                    if (onLibraryNormalSaved != null) {
                                        onLibraryNormalSaved(id)
                                    } else onBack()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = "Não foi possível salvar a playlist normal."
                                } finally {
                                    loading = false
                                }
                            }
                        }
                    },
                    onSaveFilter = {
                        if (!loading && hasConfiguredRules && !normalMode) {
                            loading = true
                            scope.launch {
                                try {
                                    // A filter is only a rule fragment. Invalid sort/limit
                                    // must never block saving otherwise valid filter rules.
                                    SmartPlaylistV2Query(rules = rule)
                                    val id = editingFilterId ?: exportedFilterId
                                        ?: UUID.randomUUID().toString()
                                    withContext(Dispatchers.IO) {
                                        filterRepo.save(SavedSmartPlaylistV2Filter(id, name, rule))
                                    }
                                    Diagnostics.event(
                                        DiagnosticCategory.UI, "smart_filter_save_success",
                                        metadata = mapOf(
                                            "mode" to when {
                                                editingFilterId != null -> "edit"
                                                creatingFilter -> "create"
                                                else -> "export"
                                            },
                                            "ruleLeaves" to smartRuleLeafCount(rule).toString(),
                                        ),
                                    )
                                    if (shouldClosePlaylistDraftAfterSavingFilter(
                                        editingFilterId, creatingFilter,
                                    )) {
                                        reset()
                                        manageTab = SmartPlaylistManageTab.FILTERS
                                        showWizard = false
                                    } else {
                                        // Export is non-destructive. The playlist's name,
                                        // rules, sort, limit, cover and navigation survive.
                                        exportedFilterId = id
                                        filterNotice = "Filtro reutilizável salvo. Continue editando a playlist."
                                        error = null
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    Diagnostics.event(
                                        DiagnosticCategory.UI, "smart_filter_save_failure",
                                        level = DiagnosticLevel.WARN,
                                        metadata = mapOf(
                                            "failureType" to failure.javaClass.simpleName,
                                            "hasReferences" to
                                                rule.referencedPlaylistIds().isNotEmpty().toString(),
                                        ),
                                    )
                                    error = "Não foi possível salvar o filtro reutilizável."
                                } finally { loading = false }
                            }
                        }
                    },
                    onPreviewAction = onPreviewAction,
                    onManage = {
                        if (playlistWizardAllowsSmartCreation(normalOnlyCreation)) {
                            manageTab = SmartPlaylistManageTab.FILTERS
                            showWizard = false
                        }
                    },
                    onBack = onBack,
                )
            }
        } else {
            // This full-screen editor owns Back; Android's system Back must
            // return from reusable filters just like the first-party back icon.
            BackHandler(enabled = pendingDeletion == null) { showWizard = true }
            val managerArrival = com.music.aria.ui.components.rememberRouteArrivalModifier(
                routeKey = "playlist-manager:${manageTab.name}",
                reduceMotion = com.music.aria.ui.LocalReduceAnimations.current,
                rootTabPrefix = "playlist-manager:",
            )
            Surface(
                modifier = Modifier.fillMaxSize().hazeSource(savedFilterHaze),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(
                    Modifier.fillMaxSize()
                        .statusBarsPadding()
                        .then(if (embeddedInLibrary) Modifier else
                            Modifier.padding(top = standaloneTopControlPadding(40.dp)))
                        .navigationBarsPadding(),
                ) {
                    PlaylistManagerChrome(
                        onBack = { showWizard = true },
                        onCreateFilter = {
                            requestEditorDestination(PendingEditorNavigation(
                                "", EditorDestination.CREATE_FILTER,
                            ))
                        },
                    )
                    if (error != null) {
                        Text(error.orEmpty(),
                            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                            color = MaterialTheme.colorScheme.error)
                    }
                    LazyColumn(
                        state = manageListState,
                        modifier = Modifier.fillMaxSize().then(managerArrival)
                            .padding(horizontal = PAGE_GUTTER),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
            if (manageTab == SmartPlaylistManageTab.FILTERS) {
            if (filtersFailure) item(key = "v2-saved-filter-error") {
                Text("Não foi possível ler os filtros salvos.",
                    color = MaterialTheme.colorScheme.error)
            }
            if (!filtersFailure && savedFilters.isEmpty()) {
                item(key = "v2-saved-filter-empty-state") {
                    PlaylistManagerEmptyState(
                        title = "Nenhum filtro salvo",
                        message = "Guarde regras para aplicá-las em outras playlists.",
                        icon = com.music.aria.ui.icons.PlaylistEditorIcons.Filters,
                    )
                }
            }
            items(savedFilters, key = { "v2-filter-" + it.id }) { filter ->
                var more by remember(filter.id) { mutableStateOf(false) }
                SettingsGroupSurface(
                    modifier = if (more) Modifier.border(
                        1.dp, appleMusicKeyColor(), RoundedCornerShape(18.dp),
                    ) else Modifier,
                ) {
                    SettingsRow(
                        title = filter.name,
                        subtitle = "${smartConditionCountLabel(smartRuleLeafCount(filter.rules))} · Filtro reutilizável",
                        reserveIconSpace = false,
                        onClick = {
                            requestEditorDestination(PendingEditorNavigation(
                                filter.id, EditorDestination.EDIT_FILTER,
                            ))
                        },
                        onLongPress = {
                            more = false
                            val captured = LongPressOrigin.consume()
                            if (captured != null) {
                                heldSavedFilterOrigin = captured
                                heldSavedFilter = filter
                            } else {
                                // A mouse or accessibility path can still use ⋯.
                                more = true
                            }
                        },
                        modifier = Modifier.testTag("playlist-saved-filter-row"),
                        trailing = {
                            Box {
                                RowMoreButton(
                                    onClick = { more = true },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                com.music.aria.ui.components.NativeCompactOverflowMenu(
                                    expanded = more,
                                    onDismissRequest = { more = false },
                                    homePlateStyle = true,
                                ) {
                                    SavedFilterMenuActions(
                                        options = savedFilterActionsForDraft(normalMode, editingNormalId)
                                            .filterNot { it == "Editar filtro" },
                                        onChoose = { option ->
                                            more = false
                                            chooseSavedFilterAction(filter, option)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
            }
            if (manageTab == SmartPlaylistManageTab.PLAYLISTS) {
            item(key = "v2-saved-title") {
                Text("Playlists inteligentes", style = MaterialTheme.typography.titleMedium)
                if (savedFailure) Text("Não foi possível carregar as definições",
                    color = MaterialTheme.colorScheme.error)
            }
            if (!savedFailure && saved.isEmpty()) {
                item(key = "v2-saved-smart-empty-state") {
                    PlaylistManagerEmptyState(
                        title = "Nenhuma playlist inteligente",
                        message = "Crie uma playlist com regras para vê-la aqui.",
                        icon = com.music.aria.ui.icons.PlaylistEditorIcons.Music,
                    )
                }
            }
            items(saved, key = { "v2-saved-" + it.id }) { item ->
                var more by remember(item.id) { mutableStateOf(false) }
                SettingsGroupSurface {
                    SettingsRow(
                        title = item.name,
                        subtitle = "${smartConditionCountLabel(smartRuleLeafCount(item.query.rules))} · Inteligente",
                        reserveIconSpace = false,
                    )
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PlaylistWizardCompactAction(
                                label = "Editar",
                                enabled = !loading,
                                onClick = {
                                    requestEditorDestination(PendingEditorNavigation(
                                        item.id, EditorDestination.EDIT_SMART,
                                    ))
                                },
                            )
                            RowMoreButton(
                                onClick = { more = true },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (more) {
                                WizardChoiceDialog(
                                    title = item.name,
                                    options = listOf("Excluir playlist"),
                                    label = { it },
                                    onChosen = {
                                        pendingDeletion = PendingSmartDeletion(
                                            item.id, item.name, false,
                                        )
                                    },
                                    onClose = { more = false },
                                )
                            }
                        }
                        if (onSavedAction != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PlaylistWizardCompactAction(
                                    label = stringResource(Res.string.smart_collection_batch_play),
                                    enabled = !loading,
                                    onClick = {
                                        onSavedAction(item.id, CanonicalCollectionIntent.PLAY_NOW)
                                    },
                                )
                                PlaylistWizardCompactAction(
                                    label = stringResource(Res.string.smart_collection_batch_queue),
                                    enabled = !loading,
                                    onClick = {
                                        onSavedAction(item.id, CanonicalCollectionIntent.ADD_TO_QUEUE)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            }
            if (manageTab == SmartPlaylistManageTab.CLASSIC) {
            item(key = "v2-classic-heading") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Text("Playlists clássicas", style = MaterialTheme.typography.titleMedium)
                    PlaylistWizardInlineAction(label = "Editor clássico", onClick = onClassic)
                }
                if (legacyFailure) Text("Não foi possível carregar as playlists clássicas",
                    color = MaterialTheme.colorScheme.error)
            }
            if (!legacyFailure && legacySaved.isEmpty()) {
                item(key = "v2-classic-empty-state") {
                    PlaylistManagerEmptyState(
                        title = "Nenhuma playlist clássica",
                        message = "As playlists do formato anterior aparecerão aqui.",
                        icon = com.music.aria.ui.icons.PlaylistEditorIcons.Library,
                    )
                }
            }
            items(legacySaved, key = { "v2-classic-" + it.id }) { original ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(original.name, modifier = Modifier.weight(1f).padding(top = 12.dp))
                    PlaylistWizardCompactAction(
                        label = "Converter cópia",
                        enabled = !loading,
                        onClick = {
                            requestEditorDestination(PendingEditorNavigation(
                                original.id, EditorDestination.COPY_CLASSIC,
                            ))
                        },
                    )
                }
            }
            }

                    }
                }
            }
        }
        if (!showWizard) {
            // Not conditional on the item: keep the host composed so the held
            // bitmap animates back into its original list row on dismissal.
            HeldContextMenu(
                item = heldSavedFilter,
                held = heldSavedFilterOrigin,
                hazeState = savedFilterHaze,
                onDismiss = {
                    heldSavedFilter = null
                    heldSavedFilterOrigin = null
                },
                onPreviewClick = { filter ->
                    heldSavedFilter = null
                    heldSavedFilterOrigin = null
                    requestEditorDestination(PendingEditorNavigation(
                        filter.id, EditorDestination.EDIT_FILTER,
                    ))
                },
            ) { filter ->
                SavedFilterMenuActions(
                    options = savedFilterActionsForDraft(normalMode, editingNormalId),
                    onChoose = { option ->
                        heldSavedFilter = null
                        heldSavedFilterOrigin = null
                        chooseSavedFilterAction(filter, option)
                    },
                )
            }
        }
        pendingDeletion?.let { pending ->
            SmartPlaylistDeletionConfirmation(
                name = pending.name,
                isFilter = pending.isFilter,
                onCancel = { pendingDeletion = null },
                onConfirm = {
                    pendingDeletion = null
                    if (!loading) {
                        loading = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    if (pending.isFilter) filterRepo.remove(pending.id)
                                    else {
                                        validateSmartPlaylistDeletionAgainstFilters(
                                            pending.id, filterRepo.list(),
                                        )
                                        repo.remove(pending.id)
                                    }
                                }
                                // A deleted filter cannot remain the backing ID
                                // of an open editor. Reset only if we were editing it.
                                if (pending.isFilter && editingFilterId == pending.id) reset()
                                if (pending.isFilter && exportedFilterId == pending.id) {
                                    exportedFilterId = null
                                    filterNotice = null
                                }
                                if (!pending.isFilter && editingId == pending.id) reset()
                                error = null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = if (pending.isFilter)
                                    "Não foi possível excluir o filtro."
                                else "Não foi possível excluir: outra playlist ou filtro pode depender desta."
                            } finally { loading = false }
                        }
                    }
                },
            )
        }

        pendingFilterReplacementId?.let { filterId ->
            BackHandler { pendingFilterReplacementId = null }
            ConfirmationAlert(
                hazeState = null,
                title = "Substituir regras atuais?",
                description = "As condições atuais do rascunho serão substituídas pelas regras do filtro selecionado. Nome, capa e ordenação serão preservados.",
                confirmLabel = "Substituir regras",
                dismissLabel = "Manter condições",
                destructive = true,
                onConfirm = {
                    pendingFilterReplacementId = null
                    val current = savedFilters.firstOrNull { it.id == filterId }
                    if (current != null) {
                        applyManagerFilter(current, SavedFilterApplication.REPLACE)
                    } else {
                        error = "Filtro não encontrado. Atualize a lista."
                    }
                },
                onDismiss = { pendingFilterReplacementId = null },
            )
        }

        pendingEditorNavigation?.let { pending ->
            BackHandler { pendingEditorNavigation = null }
            ConfirmationAlert(
                hazeState = null,
                title = "Descartar alterações?",
                description = "Abrir outro editor descartará as alterações não salvas deste rascunho.",
                confirmLabel = "Descartar e continuar",
                dismissLabel = "Continuar editando",
                destructive = true,
                onConfirm = {
                    pendingEditorNavigation = null
                    openEditorDestination(pending)
                },
                onDismiss = { pendingEditorNavigation = null },
            )
        }
        } // The same wizard, bounded only in the Library modal context.
    }
}
