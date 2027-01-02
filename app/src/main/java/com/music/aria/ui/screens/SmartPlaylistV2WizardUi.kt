package com.music.aria.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.produceState
import coil3.compose.AsyncImage
import com.music.aria.data.canvas.AppleArtistArtRepository
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import com.music.aria.ui.components.ConfirmationAlert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.music.aria.ui.components.CanonicalRatingStars
import com.music.aria.ui.components.LocalCanonicalRatingDisplay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.aria.data.listening.SavedSmartPlaylistV2Definition
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistV2Query
import com.music.aria.data.listening.SmartPlaylistV2Sort
import com.music.aria.data.listening.allowedOperators
import com.music.aria.data.listening.isTextField
import com.music.aria.data.listening.moveChild
import com.music.aria.ui.icons.PlaylistEditorIcons
import com.music.aria.ui.components.standaloneTopControlPadding
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.ui.components.ArtworkPageBackButton
import com.music.aria.ui.components.NativeDetailTrackRowFrame
import com.music.aria.ui.components.NativeDetailTrackRowLayout
import com.music.aria.ui.components.NativeTrackRowText
import com.music.aria.ui.theme.themeArtworkPalette
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalCollectionIntentPlanner
import com.music.aria.sharedui.resources.Res
import com.music.aria.sharedui.resources.smart_collection_batch_play
import com.music.aria.sharedui.resources.smart_collection_batch_queue
import org.jetbrains.compose.resources.stringResource

// The am-descomp docs/DESIGN.md and new-surface-patterns.md take priority for
// Apple Music-inspired composition. Form geometry and callbacks remain unknown
// there, so existing BitChord theme, components and tokens are documented
// fallbacks — never evidence of Apple parity.
/** Shared singular/plural copy for the editor and saved-filter manager. */
internal fun smartConditionCountLabel(count: Int, configured: Boolean = false): String {
    val label = "$count ${if (count == 1) "condição" else "condições"}"
    return if (configured) "$label ${if (count == 1) "configurada" else "configuradas"}"
    else label
}

internal enum class WizardStep { IDENTITY, EDIT, SONGS, RULES, GROUP, CATEGORIES, FIELDS, EDITOR, REVIEW }

/**
 * Every wizard step and internal tab gets a stable navigation identity.
 * Only the content uses a stationary 165ms soft fade; the old directional
 * slide felt as though the entire screen was being pushed around.
 *
 * Search text, draft edits, loading and selected track IDs must not restart
 * that fade or replace the live LazyColumn/input owner.
 */
internal fun playlistWizardArrivalKey(
    page: WizardStep,
    browseTabIndex: Int = 0,
    categoryId: String = "",
    fieldTabIndex: Int = 0,
    groupPath: List<Int> = emptyList(),
): String {
    val depth = when (page) {
        WizardStep.IDENTITY, WizardStep.EDIT -> 0
        WizardStep.SONGS, WizardStep.RULES -> 1
        WizardStep.REVIEW, WizardStep.GROUP -> 2
        WizardStep.CATEGORIES -> 3
        WizardStep.FIELDS -> 4
        WizardStep.EDITOR -> 5
    }
    val slot = when (page) {
        WizardStep.SONGS -> browseTabIndex.coerceAtLeast(0)
        WizardStep.FIELDS -> fieldTabIndex.coerceAtLeast(0)
        else -> 0
    }
    val scope = when (page) {
        WizardStep.FIELDS -> categoryId
        WizardStep.GROUP -> groupPath.joinToString(",")
        else -> ""
    }
    return "wizard:$depth:${page.name}:$slot:$scope"
}

/** Only known audio-source providers are selectable. iTunes/MusicBrainz
 * metadata must never masquerade as playable catalog endpoints here. */
internal fun playlistWizardSourceChoices(
    normalMode: Boolean,
    availableSourceKeys: List<String>,
): List<PlaylistWizardSourceChoice> {
    val sources = availableSourceKeys.distinct().filter {
        it == "local-mediastore" || it.startsWith("opensubsonic:")
    }
    val servers = sources.filter { it.startsWith("opensubsonic:") }
    val all = PlaylistWizardSourceChoice(
        value = null, title = "Todas as fontes",
        caption = when {
            sources.isEmpty() -> "Nenhuma fonte de áudio conectada no momento."
            servers.isEmpty() -> "Músicas da biblioteca local."
            else -> "Músicas do dispositivo e dos servidores conectados."
        },
        icon = PlaylistEditorIcons.Globe,
    )
    val local = PlaylistWizardSourceChoice(
        value = if (normalMode) "local-mediastore" else "local",
        title = "Música local",
        caption = "Somente os arquivos da biblioteca do dispositivo.",
        icon = PlaylistEditorIcons.Music,
    )
    return if (normalMode) listOf(all) + sources.map { source ->
        if (source == "local-mediastore") local
        else PlaylistWizardSourceChoice(
            value = source,
            title = if (servers.size > 1) "Navidrome ${servers.indexOf(source) + 1}"
                else "Navidrome",
            caption = "Músicas disponíveis neste servidor configurado.",
            icon = PlaylistEditorIcons.Audio,
        )
    } else listOf(all, local) +
        if (servers.isEmpty()) emptyList()
        else listOf(PlaylistWizardSourceChoice(
            value = "opensubsonic", title = "Navidrome",
            caption = "Aplique as regras às músicas do servidor conectado.",
            icon = PlaylistEditorIcons.Audio,
        ))
}



/**
 * The selector and its summary must resolve from the same canonical source
 * choices. Never collapse multiple Navidrome accounts into a generic title,
 * or turn an offline saved provider into an apparently connected server.
 */
internal fun playlistWizardSelectedSourceChoice(
    normalMode: Boolean,
    availableSourceKeys: List<String>,
    selectedValue: String?,
): PlaylistWizardSourceChoice {
    playlistWizardSourceChoices(normalMode, availableSourceKeys)
        .firstOrNull { it.value == selectedValue }
        ?.let { return it }
    if (!normalMode && selectedValue == "opensubsonic") {
        return PlaylistWizardSourceChoice(
            value = selectedValue, title = "Navidrome",
            caption = "Nenhum servidor Navidrome está conectado.",
            icon = PlaylistEditorIcons.Audio,
        )
    }
    return PlaylistWizardSourceChoice(
        value = selectedValue, title = "Fonte desconectada",
        caption = "A fonte salva não está disponível. As músicas adicionadas são preservadas.",
        icon = if (selectedValue?.startsWith("opensubsonic:") == true)
            PlaylistEditorIcons.Audio else PlaylistEditorIcons.Music,
    )
}

private fun operatorUiLabel(operator: SmartPlaylistRuleOperator): String = when (operator) {
    SmartPlaylistRuleOperator.EQUAL -> "É igual a"
    SmartPlaylistRuleOperator.NOT_EQUAL -> "É diferente de"
    SmartPlaylistRuleOperator.GREATER_THAN -> "É maior que"
    SmartPlaylistRuleOperator.GREATER_OR_EQUAL -> "Pelo menos"
    SmartPlaylistRuleOperator.LESS_THAN -> "É menor que"
    SmartPlaylistRuleOperator.LESS_OR_EQUAL -> "No máximo"
    SmartPlaylistRuleOperator.IS_PRESENT -> "Possui valor informado"
    SmartPlaylistRuleOperator.IS_MISSING -> "Não possui valor informado"
    SmartPlaylistRuleOperator.CONTAINS -> "Contém"
    SmartPlaylistRuleOperator.DOES_NOT_CONTAIN -> "Não contém"
    SmartPlaylistRuleOperator.STARTS_WITH -> "Começa com"
    SmartPlaylistRuleOperator.ENDS_WITH -> "Termina com"
}

private fun sortUiLabel(sort: SmartPlaylistV2Sort): String = when (sort) {
    SmartPlaylistV2Sort.RATING_DESC -> "Mais bem avaliadas"
    SmartPlaylistV2Sort.RATING_ASC -> "Menos bem avaliadas"
    SmartPlaylistV2Sort.COMPLETIONS_DESC -> "Mais reproduzidas"
    SmartPlaylistV2Sort.COMPLETIONS_ASC -> "Menos reproduzidas"
    SmartPlaylistV2Sort.DURATION_DESC -> "Mais longas"
    SmartPlaylistV2Sort.DURATION_ASC -> "Mais curtas"
    SmartPlaylistV2Sort.LAST_AUDIBLE_DESC -> "Ouvidas recentemente"
    SmartPlaylistV2Sort.LAST_AUDIBLE_ASC -> "Ouvidas há mais tempo"
    SmartPlaylistV2Sort.RECORDING_ID_ASC -> "Identificador canônico"
    SmartPlaylistV2Sort.STABLE_RANDOM -> "Aleatória estável"
    SmartPlaylistV2Sort.STABLE_RANDOM_ALBUMS -> "Álbuns em ordem aleatória"
    SmartPlaylistV2Sort.TITLE_ASC -> "Título: A a Z"
    SmartPlaylistV2Sort.TITLE_DESC -> "Título: Z a A"
    SmartPlaylistV2Sort.ARTIST_ASC -> "Artista: A a Z"
    SmartPlaylistV2Sort.ARTIST_DESC -> "Artista: Z a A"
    SmartPlaylistV2Sort.LOCAL_RATING_NEWEST -> "Avaliações mais recentes"
    SmartPlaylistV2Sort.LOCAL_RATING_OLDEST -> "Avaliações mais antigas"
}

private fun ruleUiSummary(
    rule: SmartPlaylistRule,
    names: Map<String, String>,
): String = when (rule) {
    is SmartPlaylistRule.Comparison ->
        smartConditionLabel(rule.field) +
            (if(rule.operator==SmartPlaylistRuleOperator.EQUAL && (rule.textValue!=null || rule.value!=null)) ""
             else " · " + operatorUiLabel(rule.operator)) +
            when {
                rule.textValue != null -> " · " + rule.textValue
                rule.value != null -> " · " +
                    if (rule.field == SmartPlaylistRuleField.DURATION_MS)
                        "${rule.value / 1000.0} s"
                    else rule.value.toString().removeSuffix(".0")
                else -> ""
            }
    is SmartPlaylistRule.Not -> "NÃO: " + ruleUiSummary(rule.child, names)
    is SmartPlaylistRule.Reference -> "Playlist: " +
        (names[rule.playlistId] ?: "Referência indisponível")
    is SmartPlaylistRule.Group ->
        listOfNotNull(rule.name.ifBlank { null },
            "${smartRuleLeafCount(rule)} condições · ${smartRuleJoinLabel(rule.join)}").joinToString(" · ")
}

@Composable
private fun WizardCard(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
    showChevron: Boolean = true,
    content: @Composable (() -> Unit)? = null,
) {
    // This is the exact surface and row shared with Android Settings, not
    // a separate Material3 Card with duplicated paddings and chevrons.
    SettingsGroupSurface {
        SettingsRow(
            title = title,
            subtitle = subtitle.ifBlank { null },
            onClick = onClick,
            reserveIconSpace = false,
            trailing = if (onClick != null && showChevron) null else ({}),
        )
        if (content != null) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .padding(start = ROW_INSET, end = ROW_INSET, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun WizardHeading(title: String, detail: String) {
    Column(
        modifier = Modifier.padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            title,
            modifier = Modifier.testTag("playlist-wizard-large-heading"),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (detail.isNotBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Same release hero as the native playlist detail, with actual RecordingId art. */
@Composable
private fun WizardReviewHeader(
    name: String,
    description: String,
    cover: V2DisplayRow?,
    customCoverUri: String? = null,
) {
    val palette = themeArtworkPalette()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        NativeReleaseHeaderLayout(
            title = name.ifBlank { "Sem nome" },
            credit = "",
            meta = description,
            palette = palette,
            sleeveSize = maxWidth * 0.76f,
            topInset = 0.dp,
            artwork = {
                if (customCoverUri != null) {
                    Box(Modifier.fillMaxSize()) {
                        if (cover != null) {
                            SmartPlaylistPreviewArtwork(cover, Modifier.fillMaxSize())
                        } else {
                            PlaylistWizardArtworkPlaceholder(224.dp)
                        }
                        AsyncImage(
                            model = customCoverUri,
                            contentDescription = "Capa escolhida da playlist",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                } else if (cover != null) {
                    SmartPlaylistPreviewArtwork(cover, Modifier.fillMaxSize())
                } else {
                    CoverPlaceholder(
                        icon = PlaylistEditorIcons.Music,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
            actions = {},
        )
    }
}

@Composable
private fun WizardJoinPicker(value:SmartPlaylistRuleJoin,onChange:(SmartPlaylistRuleJoin)->Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        ComposerMusicRow(title="Corresponder a",value=if(value==SmartPlaylistRuleJoin.ALL)"Todas as condições" else "Qualquer condição",
            onClick={choosing=true})
        com.music.aria.ui.components.NativeToolbarOverflowMenu(expanded=choosing,onDismissRequest={choosing=false}) {
            com.music.aria.ui.components.NativeCompactMenuItem(label="Todas as condições",selected=value==SmartPlaylistRuleJoin.ALL,
                onClick={choosing=false;onChange(SmartPlaylistRuleJoin.ALL)})
            com.music.aria.ui.components.NativeCompactMenuItem(label="Qualquer condição",selected=value==SmartPlaylistRuleJoin.ANY,
                onClick={choosing=false;onChange(SmartPlaylistRuleJoin.ANY)})
        }
    }
}

private fun iconForConditionCategory(id: String) = when (id) {
    "music" -> PlaylistEditorIcons.Music
    "ratings" -> PlaylistEditorIcons.Ratings
    "history" -> PlaylistEditorIcons.History
    "dates" -> PlaylistEditorIcons.Calendar
    "library" -> PlaylistEditorIcons.Folder
    "audio" -> PlaylistEditorIcons.Audio
    "advanced" -> PlaylistEditorIcons.Artwork
    else -> PlaylistEditorIcons.Filters
}


/**
 * The original wizard's native modal shell, reused verbatim for any playlist
 * selection, including RecordingId destinations from the unified Library.
 * Only data/rows differ; there is no second full-screen creation dialog.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistWizardSheetChrome(
    title: String,
    onClose: () -> Unit,
    canClose: Boolean = true,
    groupContent: Boolean = true,
    content: @Composable () -> Unit,
) {
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = { if (canClose) onClose() },
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
        ),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                .padding(bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .padding(start = PAGE_GUTTER, end = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                PlaylistWizardCompactAction(
                    label = "Fechar",
                    onClick = onClose,
                    enabled = canClose,
                    icon = PlaylistEditorIcons.Close,
                )
            }
            if (groupContent) {
                SettingsGroupSurface(modifier = Modifier.padding(horizontal = PAGE_GUTTER)) {
                    content()
                }
            } else content()
        }
    }
}

/** Selected choice marks use the verified Apple key, not M3 primary white/black. */
internal fun wizardChoiceSelectionTint(
    selected: Boolean,
    keyColor: Color,
    neutralColor: Color,
): Color = if (selected) keyColor else neutralColor

@Composable
internal fun <T> WizardChoiceDialog(
    title: String,
    options: List<T>,
    label: (T) -> String,
    onChosen: (T) -> Unit,
    onClose: () -> Unit,
    radioSelected: ((T) -> Boolean)? = null,
) {
    PlaylistWizardSheetChrome(title = title, onClose = onClose) {
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            itemsIndexed(options) { index, option ->
                SettingsRow(
                    title = label(option),
                    onClick = { onChosen(option); onClose() },
                    reserveIconSpace = false,
                    modifier = Modifier.testTag("playlist-choice-option-${label(option)}")
                        .then(if (radioSelected == null) Modifier else
                            Modifier.semantics { selected = radioSelected(option) }),
                    trailing = if (radioSelected != null) ({
                        Icon(
                            imageVector = if (radioSelected(option))
                                PlaylistEditorIcons.Selected else PlaylistEditorIcons.Unselected,
                            contentDescription = null,
                            tint = wizardChoiceSelectionTint(
                                selected = radioSelected(option),
                                keyColor = com.music.aria.ui.theme.appleMusicKeyColor(),
                                neutralColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier.size(22.dp),
                        )
                    }) else ({}),
                )
                if (index < options.lastIndex) RowDivider()
            }
        }
    }
}

/** Only the dedicated Library creator can offer smart or filter definitions. */
internal fun playlistWizardAllowsSmartCreation(normalOnlyCreation: Boolean): Boolean =
    !normalOnlyCreation

internal fun initialPlaylistWizardNormalMode(normalOnlyCreation: Boolean): Boolean =
    normalOnlyCreation

@Composable
internal fun SmartPlaylistV2WizardUi(
    name: String,
    rule: SmartPlaylistRule,
    hasConfiguredRules: Boolean = true,
    sort: SmartPlaylistV2Sort,
    limit: String,
    seed: String,
    preview: List<V2DisplayRow>?,
    loading: Boolean,
    error: String?,
    editingId: String?,
    editingFilterId: String?,
    creatingFilter: Boolean = false,
    filterNotice: String? = null,
    hasExportedFilter: Boolean = false,
    savedDefinitions: List<SavedSmartPlaylistV2Definition>,
    onNameChange: (String) -> Unit,
    description: String = "",
    onDescriptionChange: (String) -> Unit = {},
    coverUri: String? = null,
    onChooseCover: () -> Unit = {},
    onClearCover: () -> Unit = {},
    onRuleChange: (SmartPlaylistRule) -> Unit,
    onClearRules: () -> Unit = {},
    onSortChange: (SmartPlaylistV2Sort) -> Unit,
    onLimitChange: (String) -> Unit,
    onSeedChange: (String) -> Unit,
    onPreview: () -> Unit,
    onSave: () -> Unit,
    onSaveFilter: () -> Unit,
    normalMode: Boolean = false,
    normalOnlyCreation: Boolean = false,
    editingNormalId: String? = null,
    openingAsEdit: Boolean = false,
    startOnNormalSongs: Boolean = false,
    embeddedInLibrary: Boolean = false,
    normalRows: List<V2DisplayRow> = emptyList(),
    normalSelectedRows: List<V2DisplayRow> = emptyList(),
    normalSelectedIds: List<String> = emptyList(),
    normalSearch: String = "",
    normalLoading: Boolean = false,
    normalSourceProviderKey: String? = null,
    availableSourceKeys: List<String> = emptyList(),
    onNormalSourceChange: (String?) -> Unit = {},
    onSmartSourceChange: (String?) -> Unit = {},
    normalBrowseType: CanonicalPlaylistBrowseType = CanonicalPlaylistBrowseType.TRACKS,
    normalBrowseGroup: CanonicalPlaylistBrowseGroup? = null,
    normalGroups: List<CanonicalPlaylistBrowseGroup> = emptyList(),
    onNormalBrowseTypeChange: (CanonicalPlaylistBrowseType) -> Unit = {},
    onNormalBrowseGroupChange: (CanonicalPlaylistBrowseGroup?) -> Unit = {},
    onNormalModeChange: (Boolean) -> Unit = {},
    onNormalSearchChange: (String) -> Unit = {},
    onToggleNormalTrack: (String) -> Unit = {},
    onAddNormalAlbum: (CanonicalPlaylistBrowseGroup) -> Unit = {},
    normalAddingAlbumId: String? = null,
    normalGroupMembers: Map<String, List<String>> = emptyMap(),
    onAddNormalArtist: (CanonicalPlaylistBrowseGroup) -> Unit = {},
    onMoveNormalTrack: (String, Boolean) -> Unit = { _, _ -> },
    onSaveNormal: () -> Unit = {},
    onDeleteNormal: () -> Unit = {},
    onDeleteSmart: () -> Unit = {},
    onPreviewAction: ((SmartPlaylistV2Query, String?, CanonicalCollectionIntent) -> Unit)?,
    currentPreviewQuery: SmartPlaylistV2Query?,
    onManage: () -> Unit,
    onBack: () -> Unit,
) {
    val filterMode = editingFilterId != null || creatingFilter
    val isEditing = openingAsEdit ||
        editingId != null || editingNormalId != null || filterMode
    var page by remember {
        mutableStateOf(when {
            isEditing && normalMode && startOnNormalSongs -> WizardStep.SONGS
            isEditing -> WizardStep.EDIT
            else -> WizardStep.IDENTITY
        })
    }
    var selectedPath by remember { mutableStateOf<List<Int>>(emptyList()) }
    var expandedGroups by remember { mutableStateOf(setOf<Int>()) }
    var pendingRuleDeletion by remember { mutableStateOf<List<Int>?>(null) }
    var pendingRuleDeletionIsGroup by remember { mutableStateOf(false) }
    var targetGroupPath by remember { mutableStateOf<List<Int>>(emptyList()) }
    var selectedCategory by remember { mutableStateOf(smartConditionCategories.first()) }
    var selectedFieldTab by remember { mutableStateOf("all") }
    // Global catalog search and in-category search have separate ownership.
    // A query entered inside a category must never become a global query on Back.
    var globalSearch by remember { mutableStateOf("") }
    var categorySearch by remember { mutableStateOf("") }
    var editingPath by remember { mutableStateOf<List<Int>?>(null) }
    var addingGroup by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(smartRuleNewComparison(SmartPlaylistRuleField.TITLE)) }
    var negated by remember { mutableStateOf(false) }
    var returnAfterEditor by remember { mutableStateOf(WizardStep.GROUP) }
    var picker by remember { mutableStateOf<String?>(null) }
    // Source choices are an inline grouped card, not a separate bottom sheet.
    // Entering another wizard step or switching playlist kind resets it.
    var sourceExpanded by remember(page, normalMode) { mutableStateOf(false) }
    var creatorMoreOpen by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDeleteNormal by remember { mutableStateOf(false) }
    var confirmDeleteSmart by remember { mutableStateOf(false) }
    val names = savedDefinitions.associate { it.id to it.name }

    fun openField(field: SmartPlaylistRuleField) {
        draft = smartRuleNewComparison(field)
        negated = false
        editingPath = null
        // A field may be opened from global search or within a category.
        // Back must restore that exact catalog context, including its query.
        returnAfterEditor = page
        page = WizardStep.EDITOR
    }
    fun editAt(path: List<Int>, back: WizardStep) {
        val old = smartRuleAtPath(rule, path)
        val core = if (old is SmartPlaylistRule.Not) old.child else old
        if (core is SmartPlaylistRule.Comparison) {
            draft = core
            negated = old is SmartPlaylistRule.Not
            editingPath = path
            returnAfterEditor = back
            page = WizardStep.EDITOR
        } else {
            selectedPath = path
            page = WizardStep.GROUP
        }
    }
    // Both Back and Save should return to the containing group. Jumping
    // directly to Rules from a nested group loses the editing context.
    fun parentAfterGroup(): WizardStep =
        if (selectedPath.size > 1) {
            selectedPath = selectedPath.dropLast(1)
            WizardStep.GROUP
        } else WizardStep.RULES

    fun back() {
        if (sourceExpanded) {
            sourceExpanded = false
            return
        }
        page = when (page) {
            WizardStep.EDIT -> {
                confirmDiscard = true
                WizardStep.EDIT
            }
            WizardStep.IDENTITY -> {
                if (name.isNotBlank() || description.isNotBlank() || editingId != null || filterMode) {
                    confirmDiscard = true
                } else {
                    onBack()
                }
                WizardStep.IDENTITY
            }
            WizardStep.SONGS -> if (isEditing) WizardStep.EDIT else WizardStep.IDENTITY
            WizardStep.RULES -> if (isEditing) WizardStep.EDIT else WizardStep.IDENTITY
            WizardStep.GROUP -> parentAfterGroup()
            WizardStep.CATEGORIES -> if (addingGroup || targetGroupPath.isEmpty())
                WizardStep.RULES else WizardStep.GROUP
            WizardStep.FIELDS -> WizardStep.CATEGORIES
            WizardStep.EDITOR -> returnAfterEditor
            WizardStep.REVIEW -> if(isEditing) WizardStep.EDIT else WizardStep.IDENTITY
        }
    }
    BackHandler { back() }

    val header = when (page) {
        WizardStep.IDENTITY -> "Nova playlist"
        WizardStep.EDIT -> if (filterMode) {
            if (editingFilterId != null) "Editar filtro" else "Novo filtro"
        } else "Editar playlist"
        WizardStep.SONGS -> if (isEditing) "Editar músicas" else "Adicionar músicas"
        WizardStep.RULES -> if (filterMode) "Regras do filtro" else "Regras da playlist"
        WizardStep.GROUP -> "Editar grupo de regras"
        WizardStep.CATEGORIES -> "Adicionar condição"
        WizardStep.FIELDS -> selectedCategory.title
        WizardStep.EDITOR -> "Condição"
        WizardStep.REVIEW -> "Prévia"
    }
    // Each logical catalog route owns its scroll position. Going to an editor
    // and backing out restores that route; switching tabs scrolls to the top
    // without remounting its search TextField or losing keyboard focus.
    val routeScrollStates = remember { mutableMapOf<String, LazyListState>() }
    val routeScrollKey = when (page) {
        WizardStep.FIELDS -> "FIELDS:${selectedCategory.id}"
        WizardStep.GROUP -> "GROUP:${selectedPath.joinToString(",")}"
        else -> page.name
    }
    val pageListState = remember(routeScrollKey) {
        routeScrollStates.getOrPut(routeScrollKey) { LazyListState() }
    }
    LaunchedEffect(globalSearch) {
        if (page == WizardStep.CATEGORIES) pageListState.scrollToItem(0)
    }
    LaunchedEffect(categorySearch) {
        if (page == WizardStep.FIELDS) pageListState.scrollToItem(0)
    }
    LaunchedEffect(selectedFieldTab) {
        if (page == WizardStep.FIELDS) pageListState.scrollToItem(0)
    }
    // A shorter album/artist result set must never inherit a distant scroll
    // offset from the Songs tab. Keep the same LazyColumn and search state,
    // but reveal the top of the newly selected browse category.
    LaunchedEffect(normalBrowseType) {
        if (page == WizardStep.SONGS) pageListState.scrollToItem(0)
    }
    val canContinue = name.trim().isNotEmpty() && name.length <= 80
    val canReview = hasConfiguredRules && canContinue && runCatching {
        SmartPlaylistV2Query(rule, sort, limit.toInt(), seed.toInt())
    }.isSuccess

    val rootComposer = page==WizardStep.IDENTITY || page==WizardStep.EDIT
    val previewRequired = !isEditing && !filterMode && !normalMode
    val canCommit=canContinue && !loading && !normalLoading && normalAddingAlbumId==null &&
        (normalMode || (canReview && (!previewRequired || (preview!=null && currentPreviewQuery!=null))))
    // Root editor and the optional full preview share the same canonical query.
    LaunchedEffect(page, rule, sort, limit, seed, normalMode, canReview) {
        if ((rootComposer || page == WizardStep.REVIEW) && !normalMode && !filterMode && preview == null && canReview) {
            onPreview()
        }
    }

    // A short fade settles the content without horizontally moving the page,
    // top bar or keyboard. The same modifier handles wizard steps, song browse
    // tabs and condition-field tabs; the live LazyColumn retains input state.
    val wizardArrivalKey = playlistWizardArrivalKey(
        page = page,
        browseTabIndex = CanonicalPlaylistBrowseType.entries.indexOf(normalBrowseType),
        categoryId = selectedCategory.id,
        fieldTabIndex = smartConditionFieldTabs(selectedCategory)
            .indexOfFirst { it.key == selectedFieldTab },
        groupPath = selectedPath,
    )
    val wizardStepArrival = com.music.aria.ui.components.rememberRouteArrivalModifier(
        routeKey = wizardArrivalKey,
        reduceMotion = com.music.aria.ui.LocalReduceAnimations.current,
        style = com.music.aria.ui.components.RouteArrivalStyle.STATIONARY_SOFT_FADE,
    )

    // Do not mix the editor with the app's own scrollable library screen.
    // The caller hosts this in a full-width Dialog over the library tab bar.
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize()
                .then(if (embeddedInLibrary) Modifier else
                    Modifier.statusBarsPadding()
                        .padding(top = standaloneTopControlPadding(56.dp)))
                .imePadding(),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = PAGE_GUTTER),
            ) {
                ArtworkPageBackButton(
                    onClick = ::back,
                    hazeState = null,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(header,modifier=Modifier.align(Alignment.Center)
                    .padding(horizontal=if(rootComposer)68.dp else 60.dp)
                    .testTag("playlist-wizard-large-heading"),
                    style=MaterialTheme.typography.titleMedium,
                    color=MaterialTheme.colorScheme.onBackground,
                    textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(rootComposer) TextButton(
                    onClick=if(filterMode)onSaveFilter else if(normalMode)onSaveNormal else onSave,
                    enabled=canCommit,
                    modifier=Modifier.align(Alignment.CenterEnd).testTag("playlist-composer-save"),
                ) {
                    Text(if(isEditing)"Salvar" else "Criar",
                        color=if(canCommit)com.music.aria.ui.theme.appleMusicKeyColor()
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.55f),
                        style=MaterialTheme.typography.titleMedium)
                }
                if(!rootComposer) Box(Modifier.align(Alignment.CenterEnd)) {
                when (page) {
                    WizardStep.EDIT, WizardStep.IDENTITY -> Unit
                    WizardStep.SONGS -> ComposerToolbarAction(
                        label = "Concluir seleção",
                        enabled = !normalLoading && normalAddingAlbumId == null,
                        onClick = { page = if(isEditing)WizardStep.EDIT else WizardStep.IDENTITY },
                    )
                    WizardStep.RULES -> ComposerToolbarAction(
                        label = "Concluir regras",
                        enabled = hasConfiguredRules,
                        onClick = { page = if(isEditing)WizardStep.EDIT else WizardStep.IDENTITY },
                    )
                    WizardStep.GROUP -> ComposerToolbarAction(
                        label = "Salvar grupo",
                        onClick = { page = parentAfterGroup() },
                    )
                    WizardStep.EDITOR -> {
                        // Do not enable Add/Save for rules that the real V2
                        // query validator would reject at the review stage.
                        val valueOk = smartConditionDraftValid(draft)
                        ComposerToolbarAction(
                            label = if (editingPath != null)
                                "Salvar condição" else "Adicionar condição",
                            onClick = {
                                val added: SmartPlaylistRule =
                                    if (negated) SmartPlaylistRule.Not(draft) else draft
                                val updated = if (!hasConfiguredRules) {
                                    SmartPlaylistRule.Group(
                                        SmartPlaylistRuleJoin.ALL, listOf(added))
                                } else if (editingPath != null) {
                                    smartRuleReplaceAt(rule, editingPath!!, added)
                                } else if (addingGroup) {
                                    smartRuleAppendAt(rule, emptyList(),
                                        SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL,
                                            listOf(added)))
                                } else smartRuleAddConditionAt(rule, targetGroupPath, added)
                                onRuleChange(updated)
                                page = if (addingGroup || targetGroupPath.isEmpty())
                                    WizardStep.RULES else WizardStep.GROUP
                                addingGroup = false
                                editingPath = null
                            },
                            enabled = valueOk,
                        )
                    }
                    WizardStep.REVIEW -> {
                        ComposerToolbarAction(
                            label = if (editingId != null || editingNormalId != null)
                                "Salvar alterações" else "Criar playlist",
                            onClick = if (normalMode) onSaveNormal else onSave,
                            enabled = if (normalMode) canContinue && !loading && !normalLoading &&
                                normalAddingAlbumId == null
                                else canReview && !loading &&
                                    currentPreviewQuery != null && preview != null,
                        )

                    }
                    WizardStep.CATEGORIES, WizardStep.FIELDS -> Unit
                }
                }
            }
            LazyColumn(
                state = pageListState,
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .then(wizardStepArrival)
                    .testTag("smart-playlist-wizard-list"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 28.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(
                    if (page == WizardStep.SONGS) 0.dp else 12.dp,
                ),
            ) {

                when (page) {
                    WizardStep.IDENTITY, WizardStep.EDIT -> {
                        item {
                            if(filterMode) {
                                ComposerMusicGroup {
                                    PlaylistComposerIdentityField(name,onNameChange,"Nome do filtro",true)
                                }
                            } else {
                                val automaticCoverRows=if(normalMode)normalSelectedRows else preview.orEmpty()
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp),
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier.size(128.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(role=Role.Button,onClick=onChooseCover)
                                            .semantics { contentDescription="Escolher capa" }
                                            .testTag("playlist-cover-edit-action"),
                                    ) {
                                        if (automaticCoverRows.isNotEmpty()) {
                                            CanonicalPlaylistCoverArt(
                                                rows = automaticCoverRows,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            PlaylistWizardArtworkPlaceholder(128.dp)
                                        }
                                        if (coverUri != null) {
                                            AsyncImage(
                                                model = coverUri,
                                                contentDescription = "Capa escolhida da playlist",
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                            )
                                        }
                                        Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)
                                            .size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha=.62f)),
                                            contentAlignment=Alignment.Center) {
                                            Icon(PlaylistEditorIcons.Edit,contentDescription=null,tint=Color.White,modifier=Modifier.size(16.dp))
                                        }

                                    }
                                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                        PlaylistComposerIdentityField(name,onNameChange,"Nome da playlist",true,compact=true)
                                        PlaylistComposerIdentityField(description,{if(it.length<=5000)onDescriptionChange(it)},
                                            "Descrição (opcional)",false,compact=true)
                                        if(coverUri!=null)PlaylistWizardInlineAction("Remover capa",onClearCover,subdued=true)
                                    }
                                }
                            }
                            if(name.length>80)Text("Até 80 caracteres",color=MaterialTheme.colorScheme.error,
                                style=MaterialTheme.typography.bodySmall)
                        }
                        item {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                if(page==WizardStep.IDENTITY) {
                                    val locked=normalOnlyCreation || editingId!=null || filterMode || editingNormalId!=null
                                    Row(Modifier.weight(1f).heightIn(min=40.dp)
                                        .then(if(locked)Modifier else Modifier.clickable{picker="playlist-kind"})
                                        .testTag(if(normalMode)"playlist-kind-normal" else "playlist-kind-smart")
                                        .semantics{this.selected=true},
                                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                        Text(if(normalMode)"Normal" else "Inteligente",style=MaterialTheme.typography.bodyMedium,
                                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        if(!locked)Icon(PlaylistEditorIcons.ChevronDown,null,
                                            tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(16.dp))
                                    }
                                } else Spacer(Modifier.weight(1f))
                if (playlistWizardAllowsSmartCreation(normalOnlyCreation)) {
                    Box(modifier = Modifier.testTag("playlist-creator-overflow")) {
                        IconButton(onClick={creatorMoreOpen=true},modifier=Modifier.size(40.dp)) {
                            Icon(PlaylistEditorIcons.More,contentDescription="Mais opções",
                                tint=MaterialTheme.colorScheme.onSurface,modifier=Modifier.size(22.dp))
                        }
                        // Same compact plate as root ⋯ Settings: width, row
                        // height, corner radius, trailing icons and motion.
                        // Long explanatory labels made this popup much wider
                        // than the app's other top-bar menus.
                        com.music.aria.ui.components.NativeToolbarOverflowMenu(
                            expanded = creatorMoreOpen,
                            onDismissRequest = { creatorMoreOpen = false },
                        ) {
                            com.music.aria.ui.components.NativeCompactMenuItem(
                                label = "Seus filtros",
                                icon = PlaylistEditorIcons.Filters,
                                onClick = {
                                    creatorMoreOpen = false
                                    onManage()
                                },
                            )
                            if (!normalMode && !filterMode) {
                                com.music.aria.ui.components.NativeCompactMenuItem(
                                    label = if (hasExportedFilter)
                                        "Atualizar filtro"
                                    else "Salvar filtro",
                                    icon = PlaylistEditorIcons.Add,
                                    enabled = canReview && !loading,
                                    onClick = {
                                        creatorMoreOpen = false
                                        onSaveFilter()
                                    },
                                )
                            }
                            if (page == WizardStep.EDIT && !filterMode &&
                                (editingNormalId != null || editingId != null)) {
                                com.music.aria.ui.components.NativeCompactMenuDivider()
                                com.music.aria.ui.components.NativeCompactMenuItem(
                                    label = "Excluir playlist",
                                    icon = PlaylistEditorIcons.Delete,
                                    destructive = true,
                                    enabled = !loading,
                                    onClick = {
                                        creatorMoreOpen = false
                                        if (normalMode) confirmDeleteNormal = true
                                        else confirmDeleteSmart = true
                                    },
                                )
                            }
                        }
                    }
                }

                            }
                        }
                        item(key="composer-contents") {
                            if(normalMode) {
                                ComposerSectionHeader("Músicas",detail="${normalSelectedIds.size}",onClick={page=WizardStep.REVIEW})
                                ComposerMusicRow(title=if(isEditing)"Editar músicas" else "Adicionar músicas",
                                    icon=PlaylistEditorIcons.Add,iconTint=com.music.aria.ui.theme.appleMusicKeyColor(),accentAction=true,
                                    modifier=Modifier.testTag("playlist-composer-contents"),onClick={page=WizardStep.SONGS},trailing={})
                                ComposerMusicDivider(startInset=30.dp)
                            } else {
                                val root=rule as? SmartPlaylistRule.Group
                                ComposerSectionHeader("Condições",detail=if(hasConfiguredRules) {
                                    if(root?.join==SmartPlaylistRuleJoin.ANY)"Qualquer" else "Todas"
                                } else "Editar",onClick={page=WizardStep.RULES},modifier=Modifier.testTag("playlist-composer-contents"))
                                if(hasConfiguredRules) (root?.children ?: listOf(rule)).take(4).forEachIndexed { index,child ->
                                    ComposerClauseRow(child,names,onClick={editAt(if(root==null)emptyList() else listOf(index),WizardStep.RULES)})
                                    ComposerMusicDivider()
                                }
                                ComposerMusicRow(title="Adicionar condição",icon=PlaylistEditorIcons.Add,
                                    iconTint=com.music.aria.ui.theme.appleMusicKeyColor(),accentAction=true,trailing={},
                                    onClick={targetGroupPath=emptyList();addingGroup=false;globalSearch="";categorySearch="";
                                        routeScrollStates.remove(WizardStep.CATEGORIES.name);page=WizardStep.CATEGORIES})
                            }
                        }
                        if(!filterMode && !normalMode && hasConfiguredRules) item {
                            ComposerSectionHeader("Seleção")
                            ComposerMusicRow(title="Ordenar por",value=sortUiLabel(sort),onClick={picker="sort"})
                            ComposerMusicDivider()
                            ComposerMusicRow(title="Limite",value="$limit músicas",onClick={page=WizardStep.RULES})
                        }
                        if(!normalMode) item {
                            val selected = if (normalMode) normalSourceProviderKey
                                else if (hasConfiguredRules) smartRuleGlobalSource(rule)
                                else null
                            PlaylistWizardExpandableSourceSelector(
                                choice = playlistWizardSelectedSourceChoice(
                                    normalMode = normalMode,
                                    availableSourceKeys = availableSourceKeys,
                                    selectedValue = selected,
                                ),
                                options = playlistWizardSourceChoices(
                                    normalMode = normalMode,
                                    availableSourceKeys = availableSourceKeys,
                                ),
                                selectedValue = selected,
                                expanded = sourceExpanded,
                                onToggle = { sourceExpanded = !sourceExpanded },
                                onChoose = { source ->
                                    if (normalMode) onNormalSourceChange(source)
                                    else onSmartSourceChange(source)
                                    sourceExpanded = false
                                },
                                reduceMotion = com.music.aria.ui.LocalReduceAnimations.current,
                            )
                            if (normalMode && selected != null && selected !in availableSourceKeys) {
                                Text(
                                    "A fonte salva está desconectada; as músicas continuam na playlist.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (!normalMode && selected == "opensubsonic" &&
                                availableSourceKeys.none { it.startsWith("opensubsonic:") }) {
                                Text(
                                    "Nenhum servidor Navidrome está conectado.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if(!filterMode && (normalMode || hasConfiguredRules)) {
                            val samples=if(normalMode)normalSelectedRows else preview.orEmpty()
                            if(!normalMode || samples.size>3) item(key="composer-preview-heading") {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                    if(!normalMode) Text("Prévia",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                                    else Spacer(Modifier.weight(1f))
                                    PlaylistWizardInlineAction(label="Ver tudo",onClick={page=WizardStep.REVIEW})
                                }
                                if(!normalMode && preview==null) Text(if(canReview)"Buscando músicas…" else
                                    "Configure as condições para ver a prévia.",
                                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                if(!normalMode && preview!=null) Text(if(samples.size==1)"1 música encontrada"
                                    else "${samples.size} músicas encontradas",style=MaterialTheme.typography.bodySmall,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            item(key="composer-preview-rows") {
                                samples.take(3).forEachIndexed { index,row ->
                                    PlaylistReviewRatedRow(row)
                                    if(index<minOf(samples.size,3)-1)ComposerMusicDivider(startInset=64.dp)
                                }
                            }
                        }

                        if(normalMode) item {
                            val selected = if (normalMode) normalSourceProviderKey
                                else if (hasConfiguredRules) smartRuleGlobalSource(rule)
                                else null
                            PlaylistWizardExpandableSourceSelector(
                                choice = playlistWizardSelectedSourceChoice(
                                    normalMode = normalMode,
                                    availableSourceKeys = availableSourceKeys,
                                    selectedValue = selected,
                                ),
                                options = playlistWizardSourceChoices(
                                    normalMode = normalMode,
                                    availableSourceKeys = availableSourceKeys,
                                ),
                                selectedValue = selected,
                                expanded = sourceExpanded,
                                onToggle = { sourceExpanded = !sourceExpanded },
                                onChoose = { source ->
                                    if (normalMode) onNormalSourceChange(source)
                                    else onSmartSourceChange(source)
                                    sourceExpanded = false
                                },
                                reduceMotion = com.music.aria.ui.LocalReduceAnimations.current,
                            )
                            if (normalMode && selected != null && selected !in availableSourceKeys) {
                                Text(
                                    "A fonte salva está desconectada; as músicas continuam na playlist.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (!normalMode && selected == "opensubsonic" &&
                                availableSourceKeys.none { it.startsWith("opensubsonic:") }) {
                                Text(
                                    "Nenhum servidor Navidrome está conectado.",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }

                    }
                    WizardStep.SONGS -> {
                        item {
                            Box(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                                PlaylistWizardSearchEntry(
                                    value = normalSearch,
                                    onValueChange = onNormalSearchChange,
                                    placeholder = when (normalBrowseType) {
                                        CanonicalPlaylistBrowseType.TRACKS -> "Buscar músicas ou artistas"
                                        CanonicalPlaylistBrowseType.ALBUMS -> "Buscar álbuns"
                                        CanonicalPlaylistBrowseType.ARTISTS -> "Buscar artistas"
                                    },
                                )
                            }
                        }
                        item {
                            Box(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                                ComposerPickerTabs(
                                    options = listOf("Músicas", "Álbuns", "Artistas"),
                                    selectedIndex = CanonicalPlaylistBrowseType.entries.indexOf(normalBrowseType),
                                    onSelect = { index ->
                                        onNormalBrowseTypeChange(CanonicalPlaylistBrowseType.entries[index])
                                    },
                                )
                            }
                        }
                        item {
                            Text(if(normalAddingAlbumId!=null)"Adicionando músicas do álbum…" else "Selecionadas: ${normalSelectedIds.size}",
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier=Modifier.padding(bottom=6.dp))
                        }
                        if (normalBrowseType != CanonicalPlaylistBrowseType.TRACKS) {
                            if (normalGroups.isEmpty() && !normalLoading) item {
                                Text("Nenhum item disponível para esta pesquisa.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            normalGroups.forEach { group ->
                                val members = normalGroupMembers[group.id].orEmpty()
                                val selected = allCanonicalGroupMembersSelected(members, normalSelectedIds)
                                item(key = "group-${group.type}-${group.id}") {
                                    CanonicalPlaylistPickerGroupRow(
                                        group = group,
                                        selected = selected,
                                        loading = normalAddingAlbumId != null,
                                        onOpen = {
                                            if (group.type == CanonicalPlaylistBrowseType.ALBUMS) {
                                                onNormalBrowseGroupChange(
                                                    if (normalBrowseGroup?.id == group.id) null else group,
                                                )
                                            } else {
                                                onAddNormalArtist(group)
                                            }
                                        },
                                        onToggleGroup = {
                                            if (group.type == CanonicalPlaylistBrowseType.ALBUMS)
                                                onAddNormalAlbum(group)
                                            else onAddNormalArtist(group)
                                        },
                                    )
                                    PickerRowDivider()
                                }
                                if (group.type == CanonicalPlaylistBrowseType.ALBUMS &&
                                    normalBrowseGroup?.id == group.id) {
                                    items(normalRows, key = { "member-${group.id}-${it.id}" }) { row ->
                                        Box(Modifier.padding(start = PAGE_GUTTER)) {
                                            NormalPlaylistTrackPickerRow(
                                                row, row.id in normalSelectedIds,
                                                onToggleNormalTrack,
                                            )
                                        }
                                    }
                                    if (normalRows.isEmpty() && !normalLoading) item {
                                        Text("Nenhuma faixa disponível neste álbum.",
                                            style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        } else {
                            if (normalRows.size >= 200) item {
                                Text("Exibindo até 200 resultados. Refine a busca para encontrar outras músicas.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (normalRows.isEmpty() && !normalLoading) item {
                                Text("Nenhuma música disponível para esta pesquisa.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            items(normalRows, key = { it.id }) { row ->
                                NormalPlaylistTrackPickerRow(
                                    row, row.id in normalSelectedIds, onToggleNormalTrack,
                                )
                                PickerRowDivider()
                            }
                        }
                    }
                    WizardStep.RULES -> {
                        val root = if (hasConfiguredRules)
                            rule as? SmartPlaylistRule.Group else null
                        item {
                            if (root != null && root.children.size > 1) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "Condições",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onBackground,
                                    )
                                    WizardJoinPicker(root.join) {
                                        onRuleChange(root.copy(join = it))
                                    }
                                }
                            }
                        }
                        val children = if (!hasConfiguredRules) emptyList()
                            else root?.children ?: listOf(rule)
                        if (!hasConfiguredRules) item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Nenhuma condição adicionada",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    "Adicione uma regra para começar.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        item {
                            ComposerMusicGroup {
                            children.forEachIndexed { index, child ->
                            if(index>0)ComposerMusicDivider()
                            val path = if (root == null) emptyList() else listOf(index)
                            val core = if (child is SmartPlaylistRule.Not) child.child else child
                            val named = (core as? SmartPlaylistRule.Group)?.name.orEmpty()
                            val expanded = index in expandedGroups
                                ComposerMusicRow(
                                    title = named.ifBlank { if(core is SmartPlaylistRule.Group) "Grupo ${index + 1}" else composerRuleLabel(child,names).substringBefore(" · ") },
                                    value=if(core is SmartPlaylistRule.Group) "${smartRuleLeafCount(child)} condições" else composerRuleLabel(child,names).substringAfter(" · ","").replace(" · "," ").ifBlank{null},
                                    onClick = { editAt(path, WizardStep.RULES) },
                                    reserveIconSpace = false,
                                    trailing = {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            if(core is SmartPlaylistRule.Group) ComposerRuleIcon(
                                                label = if (expanded) "Recolher" else "Expandir",
                                                icon = if (expanded) PlaylistEditorIcons.ChevronUp
                                                    else PlaylistEditorIcons.ChevronDown,
                                                onClick = {
                                                    expandedGroups = if (expanded) expandedGroups - index
                                                        else expandedGroups + index
                                                },
                                            )
                                            ComposerRuleIcon(
                                                label = if (core is SmartPlaylistRule.Group)
                                                    "Excluir grupo" else "Excluir condição",
                                                icon = PlaylistEditorIcons.Delete,
                                                onClick = {
                                                    pendingRuleDeletion = path
                                                    pendingRuleDeletionIsGroup =
                                                        core is SmartPlaylistRule.Group
                                                },
                                            )
                                        }
                                    },
                                )
                                if (expanded) {
                                    val conditions = (core as? SmartPlaylistRule.Group)?.children
                                        ?: listOf(child)
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(
                                            start = ROW_INSET, end = ROW_INSET, bottom = 12.dp,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        conditions.forEachIndexed { i, condition ->
                                            Text(
                                                composerRuleLabel(condition, names),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            if(children.isNotEmpty())ComposerMusicDivider()
                            ComposerMusicRow(title=if(hasConfiguredRules)"Adicionar condição" else "Adicionar primeira condição",
                                icon=PlaylistEditorIcons.Add, iconTint=com.music.aria.ui.theme.appleMusicKeyColor(),accentAction=true,
                                reserveIconSpace=false,enabled=!hasConfiguredRules || (root!=null && root.children.size<64),
                                onClick={targetGroupPath=emptyList();addingGroup=false;globalSearch="";categorySearch="";
                                    routeScrollStates.remove(WizardStep.CATEGORIES.name);page=WizardStep.CATEGORIES},trailing={})
                            if(hasConfiguredRules) {
                                ComposerMusicDivider()
                                ComposerMusicRow(title="Adicionar grupo",icon=PlaylistEditorIcons.Add,accentAction=true,
                                    iconTint=com.music.aria.ui.theme.appleMusicKeyColor(),reserveIconSpace=false,
                                    enabled=root!=null&&root.children.size<64,
                                    onClick={targetGroupPath=emptyList();addingGroup=true;globalSearch="";categorySearch="";
                                        routeScrollStates.remove(WizardStep.CATEGORIES.name);page=WizardStep.CATEGORIES},trailing={})
                            }
                            }
                        }
                        if (!filterMode) item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Limite e ordenação",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                ComposerMusicGroup {
                                    ComposerMusicRow(
                                        title = "Ordenar por",
                                        value = sortUiLabel(sort),
                                        onClick = { picker = "sort" },
                                        reserveIconSpace = false,
                                    )
                                    ComposerMusicDivider()
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(
                                            horizontal = ROW_INSET, vertical = 12.dp,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        PlaylistWizardTextEntry(
                                            value = limit,
                                            onValueChange = onLimitChange,
                                            label = "Máximo de músicas",
                                            hint = "De 1 a 10.000",
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            emphasized = true,
                                        )
                                        if (sort == SmartPlaylistV2Sort.STABLE_RANDOM ||
                                            sort == SmartPlaylistV2Sort.STABLE_RANDOM_ALBUMS) {
                                            PlaylistWizardTextEntry(
                                                value = seed,
                                                onValueChange = onSeedChange,
                                                label = "Semente aleatória",
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                emphasized = true,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    WizardStep.GROUP -> {
                        val selected = runCatching { smartRuleAtPath(rule, selectedPath) }.getOrNull()
                        val core = if (selected is SmartPlaylistRule.Not) selected.child else selected
                        val group = core as? SmartPlaylistRule.Group
                        if (selected != null) item {
                            PlaylistWizardTextEntry(
                                    value = group?.name.orEmpty(),
                                    onValueChange = { text ->
                                        if (text.length <= 80) {
                                            val changed = if (group != null) {
                                                smartRuleUpdateGroup(rule, selectedPath) {
                                                    it.copy(name = text)
                                                }
                                            } else smartRuleReplaceAt(rule, selectedPath,
                                                SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL,
                                                    listOf(selected), name = text))
                                            onRuleChange(changed)
                                        }
                                    },
                                    label = "Nome (opcional)",
                                    hint = "Até 80 caracteres",
                                    emphasized = true,
                                )
                        }
                        if (group != null) {
                            item {
                                if (group.children.size > 1) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            "Combinar condições",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onBackground,
                                        )
                                        WizardJoinPicker(group.join) {
                                            val nextJoin = it
                                            onRuleChange(smartRuleUpdateGroup(
                                                rule, selectedPath,
                                            ) { current ->
                                                current.copy(join = nextJoin)
                                            })
                                        }
                                    }
                                }
                            }
                            itemsIndexed(group.children) { i, child ->
                                val path = selectedPath + i
                                var actionsOpen by remember(path) { mutableStateOf(false) }
                                ComposerMusicGroup {
                                    ComposerMusicRow(
                                        title = ruleUiSummary(child,names),
                                        modifier=Modifier.testTag("playlist-rule-child-$i"),
                                        onClick = { editAt(path, WizardStep.GROUP) },
                                        reserveIconSpace = false,
                                        trailing = {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box {
                                                    PlaylistWizardCompactAction(
                                                        label = "Opções",
                                                        icon = PlaylistEditorIcons.More,
                                                        onClick = { actionsOpen = true },
                                                    )
                                                    com.music.aria.ui.components.NativeToolbarOverflowMenu(
                                                        expanded = actionsOpen,
                                                        onDismissRequest = { actionsOpen = false },
                                                    ) {
                                                        com.music.aria.ui.components.NativeCompactMenuItem(
                                                            label = "Editar condição",
                                                            icon = PlaylistEditorIcons.Edit,
                                                            onClick = {
                                                                actionsOpen = false
                                                                editAt(path, WizardStep.GROUP)
                                                            },
                                                        )
                                                        if (i > 0) {
                                                            com.music.aria.ui.components.NativeCompactMenuItem(
                                                                label = "Mover para cima",
                                                                icon = PlaylistEditorIcons.ChevronUp,
                                                                onClick = {
                                                                    actionsOpen = false
                                                                    onRuleChange(smartRuleUpdateGroup(
                                                                        rule, selectedPath,
                                                                    ) { it.moveChild(i, i - 1) })
                                                                },
                                                            )
                                                        }
                                                        if (i < group.children.lastIndex) {
                                                            com.music.aria.ui.components.NativeCompactMenuItem(
                                                                label = "Mover para baixo",
                                                                icon = PlaylistEditorIcons.ChevronDown,
                                                                onClick = {
                                                                    actionsOpen = false
                                                                    onRuleChange(smartRuleUpdateGroup(
                                                                        rule, selectedPath,
                                                                    ) { it.moveChild(i, i + 1) })
                                                                },
                                                            )
                                                        }
                                                    }
                                                }
                                                PlaylistWizardCompactAction(
                                                    label = if (child is SmartPlaylistRule.Group ||
                                                        child is SmartPlaylistRule.Not &&
                                                        child.child is SmartPlaylistRule.Group)
                                                        "Excluir grupo" else "Excluir condição",
                                                    icon = PlaylistEditorIcons.Delete,
                                                    onClick = {
                                                        pendingRuleDeletion = path
                                                        pendingRuleDeletionIsGroup =
                                                            child is SmartPlaylistRule.Group ||
                                                            child is SmartPlaylistRule.Not &&
                                                            child.child is SmartPlaylistRule.Group
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                            item {
                                PlaylistWizardRuleActions(buildList {
                                    add(PlaylistWizardRuleAction(
                                        label = "Adicionar condição",
                                        icon = PlaylistEditorIcons.Add,
                                        enabled = group.children.size < 64,
                                        onClick = {
                                            targetGroupPath = selectedPath
                                            addingGroup = false
                                            globalSearch = ""
                                            categorySearch = ""
                                            routeScrollStates.remove(WizardStep.CATEGORIES.name)
                                            page = WizardStep.CATEGORIES
                                        },
                                    ))
                                    add(PlaylistWizardRuleAction(
                                        label = "Grupo aninhado",
                                        icon = PlaylistEditorIcons.Folder,
                                        enabled = group.children.size < 64,
                                        onClick = {
                                            onRuleChange(smartRuleAddConditionAt(
                                                rule, selectedPath,
                                                SmartPlaylistRule.Group(
                                                    SmartPlaylistRuleJoin.ALL,
                                                    listOf(smartRuleNewComparison(
                                                        SmartPlaylistRuleField.AUDIBLE_COMPLETIONS,
                                                    )),
                                                ),
                                            ))
                                        },
                                    ))
                                    if (savedDefinitions.isNotEmpty()) {
                                        add(PlaylistWizardRuleAction(
                                            label = "Usar playlist salva",
                                            icon = PlaylistEditorIcons.Library,
                                            onClick = { picker = "reference" },
                                        ))
                                    }
                                    if (selected is SmartPlaylistRule.Not) {
                                        add(PlaylistWizardRuleAction(
                                            label = "Remover negação",
                                            icon = PlaylistEditorIcons.Unselected,
                                            onClick = {
                                                onRuleChange(smartRuleReplaceAt(
                                                    rule, selectedPath, selected.child,
                                                ))
                                            },
                                        ))
                                    }
                                })
                            }
                        } else if (selected != null) {
                            item {
                                WizardCard(
                                    "Condição deste grupo",
                                    ruleUiSummary(selected, names),
                                    onClick = { editAt(selectedPath, WizardStep.GROUP) },
                                )
                            }
                            item {
                                PlaylistWizardRuleActions(buildList {
                                    add(PlaylistWizardRuleAction(
                                        label = "Adicionar condição",
                                        icon = PlaylistEditorIcons.Add,
                                        onClick = {
                                            targetGroupPath = selectedPath
                                            addingGroup = false
                                            globalSearch = ""
                                            categorySearch = ""
                                            routeScrollStates.remove(WizardStep.CATEGORIES.name)
                                            page = WizardStep.CATEGORIES
                                        },
                                    ))
                                    if (selected is SmartPlaylistRule.Not) {
                                        add(PlaylistWizardRuleAction(
                                            label = "Remover negação",
                                            icon = PlaylistEditorIcons.Unselected,
                                            onClick = {
                                                onRuleChange(smartRuleReplaceAt(
                                                    rule, selectedPath, selected.child,
                                                ))
                                            },
                                        ))
                                    }
                                    if (core is SmartPlaylistRule.Reference) {
                                        add(PlaylistWizardRuleAction(
                                            label = "Trocar playlist referenciada",
                                            icon = PlaylistEditorIcons.Library,
                                            onClick = { picker = "replaceReference" },
                                        ))
                                    }
                                })
                            }
                        }
                    }
                    WizardStep.CATEGORIES -> {
                        item {
                            PlaylistWizardSearchEntry(globalSearch, { globalSearch = it }, "Buscar condições")
                        }
                        if (globalSearch.isNotBlank()) {
                            val matches = smartConditionSearch(globalSearch)
                            if (matches.isEmpty()) item {
                                Text(
                                    "Nenhuma condição encontrada.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 16.dp),
                                )
                            } else item {
                                PlaylistWizardFieldList(matches.map { field ->
                                    PlaylistWizardNavOption(
                                        title = smartConditionLabel(field),
                                        description = if (smartConditionDescription(field).startsWith(
                                            "A condição usa somente")) "" else smartConditionDescription(field),
                                        icon = iconForConditionCategory(
                                            smartConditionCategories.firstOrNull { field in it.fields }?.id ?: "music"),
                                        onClick = { openField(field) },
                                    )
                                })
                            }
                        } else {
                            items(smartConditionCategories, key={it.id}) { category ->
                                val openCategory = {
                                    selectedCategory=category;selectedFieldTab="all";categorySearch=""
                                    routeScrollStates.remove("FIELDS:${category.id}");page=WizardStep.FIELDS
                                }
                                Column(Modifier.fillMaxWidth().then(if(category==smartConditionCategories.first())
                                    Modifier.testTag("playlist-composer-category-list") else Modifier)) {
                                    ComposerSectionHeader(category.title,detail=if(category.fields.size>3)"Ver tudo" else null,
                                        onClick=openCategory)
                                    category.fields.take(3).forEachIndexed { i,field ->
                                        ComposerMusicRow(title=smartConditionLabel(field),onClick={selectedCategory=category;openField(field)})
                                        if(i<minOf(category.fields.size,3)-1)ComposerMusicDivider()
                                    }
                                }
                            }
                        }
                    }
                    WizardStep.FIELDS -> {
                        item {
                            PlaylistWizardSearchEntry(
                                categorySearch, {
                                    categorySearch = it
                                    // The search entry says "nesta categoria": it must
                                    // search across all sub-tabs, not just the last tab
                                    // selected while browsing the catalog.
                                    if (it.isNotBlank()) selectedFieldTab = "all"
                                }, "Buscar nesta categoria")
                        }
                        val tabs = smartConditionFieldTabs(selectedCategory)
                        if (tabs.isNotEmpty()) item {
                            PlaylistWizardFieldTabs(
                                tabs = tabs,
                                selectedKey = selectedFieldTab,
                                onSelect = { selectedFieldTab = it },
                            )
                        }
                        val selectedFields = tabs.firstOrNull { it.key == selectedFieldTab }?.fields
                        val matches = smartConditionSearch(categorySearch, selectedCategory)
                            .filter { selectedFields == null || it in selectedFields }
                        if (matches.isNotEmpty()) item {
                            PlaylistWizardFieldList(matches.map { field ->
                                PlaylistWizardNavOption(
                                    title = smartConditionLabel(field),
                                    description = if (smartConditionDescription(field).startsWith(
                                        "A condição usa somente")) "" else smartConditionDescription(field),
                                    icon = iconForConditionCategory(selectedCategory.id),
                                    onClick = { openField(field) },
                                )
                            })
                        }
                        if (matches.isEmpty()) item {
                            Text(
                                "Nenhuma condição encontrada.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                        if (selectedCategory.id == "library") item {
                            Text(
                                "Pastas e caminhos exigem arquivos locais com localização verificada.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    WizardStep.EDITOR -> {
                        item {
                            Text(smartConditionLabel(draft.field),style=MaterialTheme.typography.titleLarge,
                                color=MaterialTheme.colorScheme.onBackground,modifier=Modifier.padding(top=12.dp,bottom=4.dp))
                        }
                        item {
                            ComposerMusicGroup {
                                ComposerMusicRow(
                                    title = "Comparação",
                                    value = operatorUiLabel(draft.operator),
                                    onClick = { picker = "operator" },
                                    reserveIconSpace = false,

                                )
                                Column(
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                val presence = draft.operator == SmartPlaylistRuleOperator.IS_PRESENT ||
                                    draft.operator == SmartPlaylistRuleOperator.IS_MISSING
                                if (presence) {
                                    Text(
                                        "Verifica se este metadado está presente ou ausente.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    if (draft.field == SmartPlaylistRuleField.SOURCE_KIND) {
                                        PlaylistWizardSegmented(
                                            first = "Dispositivo",
                                            second = "OpenSubsonic",
                                            firstSelected = draft.textValue == "local",
                                            onSelectFirst = {
                                                draft = draft.copy(value = null, textValue = "local")
                                            },
                                            onSelectSecond = {
                                                draft = draft.copy(
                                                    value = null, textValue = "opensubsonic")
                                            },
                                        )
                                    } else if (draft.field.isTextField()) {
                                        ComposerConditionEntry(
                                            value = draft.textValue.orEmpty(),
                                            onValueChange = {
                                                draft = draft.copy(textValue = it, value = null)
                                            },
                                            label = when (draft.field) {
                                                SmartPlaylistRuleField.RELEASE_GROUP_TYPE ->
                                                    "Tipo (ex.: Single, Album, EP)"
                                                SmartPlaylistRuleField.LOCAL_GENRE ->
                                                    "Gênero da música (ex.: K-pop)"
                                                SmartPlaylistRuleField.ARTIST_COUNTRY ->
                                                    "Código do país (ex.: BR, KR)"
                                                SmartPlaylistRuleField.LOCAL_FOLDER ->
                                                    "Pasta (ex.: Music/Kpop)"
                                                SmartPlaylistRuleField.LOCAL_FILE_PATH ->
                                                    "Caminho do arquivo"
                                                SmartPlaylistRuleField.LOCAL_FILE_EXTENSION ->
                                                    "Extensão (ex.: FLAC)"
                                                SmartPlaylistRuleField.RELEASE_TITLE ->
                                                    "Nome do álbum"
                                                else -> "Texto a comparar"
                                            },
                                        )
                                    } else {
                                        var numericText by remember(draft.field, editingPath) {
                                            val shown = if (draft.field == SmartPlaylistRuleField.DURATION_MS)
                                                draft.value?.div(1000.0) else draft.value
                                            mutableStateOf(shown?.toString()?.removeSuffix(".0").orEmpty())
                                        }
                                        ComposerConditionEntry(
                                            value = numericText,
                                            onValueChange = { raw ->
                                                numericText = raw
                                                val number = raw.replace(',', '.').toDoubleOrNull()
                                                draft = draft.copy(value = number?.let {
                                                    if (draft.field == SmartPlaylistRuleField.DURATION_MS)
                                                        it * 1000.0 else it
                                                }, textValue = null)
                                            },
                                            label = when (draft.field) {
                                                SmartPlaylistRuleField.DURATION_MS -> "Duração (segundos)"
                                                SmartPlaylistRuleField.ORIGINAL_RELEASE_YEAR ->
                                                    "Ano do primeiro lançamento (ex.: 2018)"
                                                SmartPlaylistRuleField.RELEASE_YEAR ->
                                                    "Ano desta edição (ex.: 2024)"
                                                SmartPlaylistRuleField.DISC_NUMBER ->
                                                    "Número do disco (ex.: 2)"
                                                SmartPlaylistRuleField.TOTAL_SKIPS ->
                                                    "Quantidade total de pulos"
                                                SmartPlaylistRuleField.DAYS_SINCE_LAST_SKIP ->
                                                    "Dias desde a última pulada"
                                                SmartPlaylistRuleField.LOCAL_BITRATE_KBPS ->
                                                    "Bitrate (kbps)"
                                                else -> "Valor numérico"
                                            },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        )
                                    }
                                }
                                }
                            }
                        }
                        item {
                            ComposerMusicGroup {
                                ComposerMusicDivider()
                                ComposerMusicRow(
                                    title = "Inverter condição",
                                    onClick = { negated = !negated },
                                    reserveIconSpace = false,
                                    trailing = {
                                        androidx.compose.material3.Switch(
                                            checked=negated,onCheckedChange={negated=it},
                                            colors=com.music.aria.ui.components.appleSettingsSwitchColors())
                                    },
                                )
                            }
                        }
                        item {
                            Text(smartConditionDescription(draft.field),style=MaterialTheme.typography.bodySmall,
                                color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=6.dp))
                        }
                    }
                    WizardStep.REVIEW -> {
                        item {
                            WizardReviewHeader(
                                name = name.trim(),
                                description = if (normalMode)
                                    "Playlist normal · ${normalSelectedIds.size} músicas"
                                else "Playlist inteligente · ${smartRuleLeafCount(rule)} condições",
                                cover = if (normalMode) normalSelectedRows.firstOrNull()
                                    else preview?.firstOrNull(),
                                customCoverUri = coverUri,
                            )
                        }
                        if (description.isNotBlank()) {
                            item(key = "playlist-review-description") {
                                AboutSection(
                                    title = "Sobre a playlist",
                                    text = description,
                                    palette = themeArtworkPalette(),
                                    horizontalPadding = 0.dp,
                                )
                            }
                        }
                        if (normalMode) {
                            item {
                                WizardCard(
                                    "Fontes de origem",
                                    when (normalSourceProviderKey) {
                                        null -> "Todas as fontes disponíveis"
                                        "local-mediastore" -> "Música local"
                                        else -> if (normalSourceProviderKey in availableSourceKeys)
                                            "Servidor (Navidrome)"
                                        else "Servidor não disponível"
                                    },
                                    onClick = { page = if(isEditing)WizardStep.EDIT else WizardStep.IDENTITY },
                                )
                            }
                            if (normalSelectedIds.isEmpty()) item {
                                Text(
                                    "Nenhuma música selecionada. Você poderá adicionar faixas depois.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            items(normalSelectedRows, key = { it.id }) { row ->
                                PlaylistReviewRatedRow(row)
                            }
                        } else {
                        item {
                            WizardCard(
                                "Fontes de origem",
                                when (smartRuleGlobalSource(rule)) {
                                    "local" -> "Somente música local"
                                    "opensubsonic" -> "Somente servidor atual (Navidrome)"
                                    else -> "Todas as fontes (respeitando as condições configuradas)"
                                },
                                onClick = { page = WizardStep.IDENTITY },
                            )
                        }
                        item {
                            ComposerMusicGroup {
                                ComposerMusicRow(
                                    title = "Regras aplicadas",
                                    subtitleContent = {
                                        Text(
                                            ruleUiSummary(rule, names),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    onClick = { page = WizardStep.RULES },
                                    reserveIconSpace = false,
                                )
                            }
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Prévia",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Text(
                                    if (preview == null) "Buscando músicas…"
                                    else if (preview.size == 1) "1 música encontrada"
                                    else "${preview.size} músicas encontradas",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(preview.orEmpty().take(24), key = { it.id }) { row ->
                            PlaylistReviewRatedRow(row)
                        }
                        if ((preview?.size ?: 0) > 24) item {
                            Text("Exibindo as primeiras 24 músicas da prévia.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        }
                    }
                }
                if (filterNotice != null) item {
                    Text(filterNotice, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (error != null) item {
                    Text(error, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (loading) item { NativeLoadingSpinner() }
            }
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = if(page==WizardStep.SONGS)12.dp else 0.dp, top = if(page==WizardStep.SONGS)8.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {


            }
        }
    }

    // The full-screen editor captures back itself; an open native alert must
    // dismiss before that back action attempts to leave the draft.
    BackHandler(enabled = confirmDiscard || confirmDeleteNormal || confirmDeleteSmart) {
        confirmDiscard = false
        confirmDeleteNormal = false
        confirmDeleteSmart = false
    }
    if (confirmDiscard) {
        ConfirmationAlert(
            hazeState = null, // Wizard lives in a separate full-screen Dialog.
            title = "Descartar alterações?",
            description = "O rascunho desta playlist não será salvo.",
            confirmLabel = "Descartar",
            dismissLabel = "Continuar editando",
            destructive = true,
            onConfirm = {
                confirmDiscard = false
                onBack()
            },
            onDismiss = { confirmDiscard = false },
        )
    }

    if (confirmDeleteNormal) {
        ConfirmationAlert(
            hazeState = null,
            title = "Excluir playlist normal?",
            description = "A lista de músicas selecionadas será removida do dispositivo. As músicas originais não serão apagadas.",
            confirmLabel = "Excluir",
            destructive = true,
            onConfirm = {
                confirmDeleteNormal = false
                onDeleteNormal()
            },
            onDismiss = { confirmDeleteNormal = false },
        )
    }

    pendingRuleDeletion?.let { path ->
        ConfirmationAlert(
            hazeState = null,
            title = if (pendingRuleDeletionIsGroup) "Excluir grupo de regras?"
                else "Excluir condição?",
            description = "Esta exclusão altera a lógica da playlist. " +
                "Nenhuma música original será apagada.",
            confirmLabel = "Excluir",
            destructive = true,
            onConfirm = {
                val updated = smartRuleRemovePruningEmptyGroups(rule, path)
                pendingRuleDeletion = null
                if (updated == null) onClearRules() else onRuleChange(updated)
                selectedPath = emptyList()
                expandedGroups = emptySet()
                page = WizardStep.RULES
            },
            onDismiss = { pendingRuleDeletion = null },
        )
    }

    if (confirmDeleteSmart) {
        ConfirmationAlert(
            hazeState = null,
            title = "Excluir playlist inteligente?",
            description = "A playlist salva será removida do dispositivo. Suas músicas originais não serão apagadas. Playlists que dependem dela podem impedir a exclusão.",
            confirmLabel = "Excluir",
            destructive = true,
            onConfirm = {
                confirmDeleteSmart = false
                onDeleteSmart()
            },
            onDismiss = { confirmDeleteSmart = false },
        )
    }
    if (picker == "playlist-kind") {
        WizardChoiceDialog("Tipo de playlist", listOf(true,false), { if(it)"Normal" else "Inteligente" },
            onChosen=onNormalModeChange,onClose={picker=null},radioSelected={it==normalMode})
    }
    if (picker == "sort") {
        WizardChoiceDialog("Ordenar músicas", SmartPlaylistV2Sort.entries, ::sortUiLabel,
            onChosen = onSortChange, onClose = { picker = null },
            radioSelected = { it == sort })
    }
    if (picker == "operator") {
        WizardChoiceDialog("Comparar por", draft.field.allowedOperators(), ::operatorUiLabel,
            onChosen = { op ->
                val presence = op == SmartPlaylistRuleOperator.IS_PRESENT ||
                    op == SmartPlaylistRuleOperator.IS_MISSING
                draft = draft.copy(
                    operator = op,
                    value = if (presence || draft.field.isTextField()) null else draft.value ?:
                        when (draft.field) {
                            SmartPlaylistRuleField.DURATION_MS -> 180_000.0
                            SmartPlaylistRuleField.RELEASE_YEAR -> 2026.0
                            SmartPlaylistRuleField.EXPLICIT_RATING -> 3.0
                            else -> 1.0
                        },
                    textValue = if (presence || !draft.field.isTextField()) null
                        else draft.textValue ?: "",
                )
            }, onClose = { picker = null },
            radioSelected = { it == draft.operator })
    }
    if (picker == "reference" || picker == "replaceReference") {
        WizardChoiceDialog("Playlist salva", savedDefinitions, { it.name },
            onChosen = { saved ->
                if (picker == "replaceReference") {
                    val selected = smartRuleAtPath(rule, selectedPath)
                    val changed: SmartPlaylistRule =
                        SmartPlaylistRule.Reference(saved.id)
                    onRuleChange(smartRuleReplaceAt(rule, selectedPath,
                        if (selected is SmartPlaylistRule.Not) SmartPlaylistRule.Not(changed)
                        else changed))
                } else {
                    onRuleChange(smartRuleAppendAt(rule, selectedPath,
                        SmartPlaylistRule.Reference(saved.id)))
                }
            }, onClose = { picker = null })
    }
}

/** Native list row plus canonical, account-scoped rating strip. */
@Composable
private fun PlaylistReviewRatedRow(row: V2DisplayRow) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            LibraryRow(
                title = row.title, subtitle = row.artist, imageUrl = null,
                horizontalPadding = 0.dp,
                artwork = {
                    SmartPlaylistPreviewArtwork(row = row, modifier = Modifier.fillMaxSize())
                },
            )
        }
        CanonicalRatingStars(
            rating = row.canonicalPlaylistRating(LocalCanonicalRatingDisplay.current),
            modifier = Modifier.padding(end = 4.dp),
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** The same cached Apple Music artist photograph as DetailScreen, with art fallback. */
@Composable
private fun PlaylistWizardArtistArtwork(group: CanonicalPlaylistBrowseGroup) {
    val art by produceState(
        initialValue = AppleArtistArtRepository.cached(group.title),
        key1 = group.title,
    ) { value = AppleArtistArtRepository.artFor(group.title) }
    if (art != null) {
        AsyncImage(
            model = art?.heroUrl, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
    } else if (group.artworkRow != null) {
        SmartPlaylistPreviewArtwork(group.artworkRow, Modifier.fillMaxSize())
    } else PlaylistWizardArtworkPlaceholder(52.dp)
}

/** A native SongRow-size divider, indented past the 52dp artwork. */
@Composable
private fun PickerRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 66.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline,
    )
}

/** Reuses SongRow's native frame, thumbnail width, baseline and selection glyph. */
@Composable
private fun CanonicalPlaylistPickerGroupRow(
    group: CanonicalPlaylistBrowseGroup,
    selected: Boolean,
    loading: Boolean,
    onOpen: () -> Unit,
    onToggleGroup: () -> Unit,
) {
    val album = group.type == CanonicalPlaylistBrowseType.ALBUMS
    NativeDetailTrackRowLayout(
        onClick = onOpen,
        modifier = Modifier.testTag("canonical-${if (album) "album" else "artist"}-picker-${group.id}"),
        horizontalInset = 0.dp,
        showRatingSlot = false,
        rating = {},
        background = Color.Transparent,
        leading = {
            val artworkShape = if (album) RoundedCornerShape(8.dp) else CircleShape
            Box(Modifier.size(52.dp).clip(artworkShape)) {
                if (!album) PlaylistWizardArtistArtwork(group)
                else if (group.artworkRow != null) {
                    SmartPlaylistPreviewArtwork(group.artworkRow, Modifier.fillMaxSize())
                } else PlaylistWizardArtworkPlaceholder(52.dp)
            }
        },
        title = {
            Text(
                group.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = {
            Text(
                if (album) group.artworkRow?.artist.orEmpty() else "Artista",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        actions = {
            NativeLibrarySelectionAction(
                selected = selected,
                enabled = !loading,
                label = when {
                    album && selected -> "Remover álbum selecionado"
                    album -> "Adicionar álbum inteiro"
                    selected -> "Remover artista selecionado"
                    else -> "Adicionar artista inteiro"
                },
                onToggle = onToggleGroup,
                tag = "playlist-wizard-group-selection", minimal=true,
            )
        },
    )
}

@Composable
private fun NormalPlaylistTrackPickerRow(
    row: V2DisplayRow,
    selected: Boolean,
    onToggle: (String) -> Unit,
) {
    NativeDetailTrackRowLayout(
        onClick = { onToggle(row.id) },
        modifier = Modifier.testTag("canonical-track-picker-${row.id}"),
        horizontalInset = 0.dp,
        showRatingSlot = false,
        rating = {},
        background = Color.Transparent,
        leading = {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp))) {
                SmartPlaylistPreviewArtwork(row, Modifier.fillMaxSize())
            }
        },
        title = {
            Text(
                row.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        subtitle = {
            Text(
                row.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        actions = {
            NativeLibrarySelectionAction(
                selected = selected,
                label = if (selected) "Remover música" else "Adicionar música",
                onToggle = { onToggle(row.id) },
                tag = "playlist-wizard-track-selection", minimal=true,
            )
        },
    )
}

/** Name and description are edited directly, without form-card labels and repeated hints. */
@Composable
private fun PlaylistComposerIdentityField(value:String,onValueChange:(String)->Unit,label:String,prominent:Boolean,compact:Boolean=false) {
    val tone=MaterialTheme.colorScheme.onSurface
    val style=if(prominent)MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium
    Box(Modifier.fillMaxWidth().heightIn(min=if(compact)40.dp else if(prominent)56.dp else 52.dp).padding(horizontal=if(compact)0.dp else 16.dp,vertical=if(compact)4.dp else 12.dp),
        contentAlignment=Alignment.CenterStart) {
        BasicTextField(value=value,onValueChange=onValueChange,singleLine=prominent,
            textStyle=style.copy(color=if(prominent)tone else MaterialTheme.colorScheme.onSurfaceVariant),cursorBrush=SolidColor(com.music.aria.ui.theme.appleMusicKeyColor()),
            modifier=Modifier.fillMaxWidth().semantics { contentDescription=label },
            decorationBox={inner->
                Box {
                    if(value.isEmpty())Text(label,style=style,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            })
    }
}

@Composable
private fun ComposerToolbarAction(label:String, onClick:()->Unit, enabled:Boolean=true) {
    TextButton(onClick=onClick,enabled=enabled,modifier=Modifier.testTag("playlist-commit-$label").semantics{contentDescription=label}) {
        Text("OK",style=MaterialTheme.typography.titleMedium,color=if(enabled)com.music.aria.ui.theme.appleMusicKeyColor()
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.55f))
    }
}

@Composable
private fun ComposerConditionEntry(value:String,onValueChange:(String)->Unit,label:String,
    keyboardOptions:KeyboardOptions=KeyboardOptions.Default) {
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(value=value,onValueChange=onValueChange,singleLine=true,keyboardOptions=keyboardOptions,
            modifier=Modifier.fillMaxWidth().heightIn(min=38.dp).semantics{contentDescription=label},
            textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),
            cursorBrush=SolidColor(com.music.aria.ui.theme.appleMusicKeyColor()),
            decorationBox={inner -> Box(contentAlignment=Alignment.CenterStart) {
                if(value.isEmpty())Text("Digite aqui",style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                inner()
            }})
        HorizontalDivider(thickness=0.5.dp,color=MaterialTheme.colorScheme.outline)
    }
}

private fun composerRuleLabel(rule:SmartPlaylistRule,names:Map<String,String>):String =
    ruleUiSummary(rule,names).replace("Gênero musical","Gênero").replace("Título da música","Título")
        .replace("Não possui valor informado","Não informado").replace("Possui valor informado","Informado")

@Composable
private fun ComposerRuleIcon(label:String,icon:androidx.compose.ui.graphics.vector.ImageVector,onClick:()->Unit) {
    IconButton(onClick=onClick,modifier=Modifier.size(40.dp)) {
        Icon(icon,contentDescription=label,tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(20.dp))
    }
}

@Composable
private fun ComposerClauseRow(rule:SmartPlaylistRule,names:Map<String,String>,onClick:()->Unit,
    trailing:(@Composable ()->Unit)?=null) {
    val summary=composerRuleLabel(rule,names)
    val parts=summary.split(" · ",limit=2)
    val detail=parts.getOrNull(1)?.replace(" · "," ")
    ComposerMusicRow(title=parts.first(),value=detail,onClick=onClick,trailing=trailing)
}
