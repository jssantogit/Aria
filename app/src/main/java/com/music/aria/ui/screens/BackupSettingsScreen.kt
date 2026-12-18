package com.music.aria.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.provider.DocumentsContract
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.aria.R
import com.music.aria.data.stats.AutomaticBackup
import com.music.aria.data.stats.BackupCenter
import com.music.aria.data.stats.BackupComponent
import com.music.aria.data.stats.BackupSource
import com.music.aria.data.stats.PreparedBackup
import com.music.aria.data.stats.AmsRestoreSearchProgress
import com.music.aria.ui.components.ChoiceAlert
import com.music.aria.ui.components.ConfirmationAlert
import com.music.aria.ui.components.LocalNeutralOverlayHazeState
import com.music.aria.ui.components.NativeAlertHost
import com.music.aria.ui.components.applePrimaryButtonColors
import com.music.aria.ui.components.appleSettingsSwitchColors
import com.music.aria.ui.theme.ariaAccentColor
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import java.util.Date

private tailrec fun Context.backupHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext === this) null else baseContext.backupHostActivity()
    else -> null
}

@Composable
internal fun BackupSettingsContent(
    section: SettingsSection,
    navigate: (SettingsSection?) -> Unit,
    scrollToProgress: suspend () -> Unit = {},
    transfer: BackupOperationViewModel = viewModel(),
) {
    if (section == SettingsSection.BACKUP_AUTOMATIC_CONFIG) {
        AutomaticBackupConfiguration { navigate(SettingsSection.BACKUP) }
        return
    }
    if (section == SettingsSection.BACKUP_RESTORE) {
        val activity = LocalContext.current.backupHostActivity()
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle, transfer) {
            fun stopOnLeave() {
                if (activity?.isChangingConfigurations != true) transfer.leaveAmsRestoreSurface()
            }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) stopOnLeave()
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                stopOnLeave()
            }
        }
    }
    val state by transfer.state.collectAsStateWithLifecycle()
    var confirmRestore by remember { mutableStateOf(false) }
    val createPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), transfer::create)
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), transfer::prepare)
    val chooseFile = { restorePicker.launch(arrayOf("application/json", "text/plain", "*/*")) }

    if (section == SettingsSection.BACKUP) {
        val runningOrFinished = state.progress != null
        SettingsGroup(topSpacing = 0.dp) {
            SettingsRow(
                icon = Icons.Rounded.FileUpload,
                title = stringResource(R.string.backup_create_title),
                enabled = !state.busy || state.operation == BackupOperation.CREATE,
                onClick = {
                    if ((state.operation == BackupOperation.CREATE && runningOrFinished) ||
                        transfer.begin(BackupOperation.CREATE)) navigate(SettingsSection.BACKUP_CREATE)
                },
                modifier = Modifier.testTag("backup-create-route"),
            )
            RowDivider()
            SettingsRow(
                icon = Icons.Rounded.FileDownload,
                title = stringResource(R.string.backup_restore_title),
                enabled = !state.busy || state.operation == BackupOperation.RESTORE,
                onClick = {
                    if (state.operation == BackupOperation.RESTORE && (runningOrFinished || state.readingDocument)) {
                        navigate(SettingsSection.BACKUP_RESTORE)
                    } else if (transfer.begin(BackupOperation.RESTORE)) {
                        navigate(SettingsSection.BACKUP_RESTORE)
                        chooseFile()
                    }
                },
                modifier = Modifier.testTag("backup-restore-file"),
            )
        }
        AutomaticBackupSettings { navigate(SettingsSection.BACKUP_AUTOMATIC_CONFIG) }
        return
    }

    val operation = if (section == SettingsSection.BACKUP_CREATE) BackupOperation.CREATE else BackupOperation.RESTORE
    // Navigation can outlive the ViewModel after process death. Recreate only
    // an empty selection screen; do not replay an SAF request or confirmation.
    LaunchedEffect(operation) {
        if (state.operation != operation) transfer.begin(operation)
    }
    val progress = state.progress?.takeIf { state.operation == operation }
    LaunchedEffect(progress != null) { if (progress != null) scrollToProgress() }
    if (progress != null) {
        BackupTransferProgress(
            progress, state.restore, amsRestoreProgress = state.amsRestoreProgress,
            onStopAmsSearch = transfer::stopAmsRestoreSearch,
            amsSearchStopRequested = state.amsSearchStopRequested,
        ) {
            if (transfer.finish()) navigate(SettingsSection.BACKUP)
        }
        return
    }

    if (operation == BackupOperation.CREATE) {
        BackupComponentSelection(BackupComponent.all, state.selectedMask, transfer::select, state.busy)
        BackupAction(
            label = stringResource(R.string.backup_create_title),
            enabled = !state.busy && BackupComponent.selection(state.selectedMask).isNotEmpty(),
            onClick = {
                if (transfer.chooseCreateTarget()) createPicker.launch(BackupCenter.suggestedName())
            },
            tag = "backup-create-confirm",
        )
        return
    }

    val file = state.document
    if (state.readingDocument) {
        BackupNotice(stringResource(R.string.backup_processing))
    } else if (file == null || file.available.isEmpty()) {
        if (file != null) BackupNotice(stringResource(R.string.backup_no_supported_components))
        else if (state.invalidDocument) BackupNotice(
            stringResource(R.string.import_failed, stringResource(R.string.unknown_error)),
        )
        SettingsGroup(topSpacing = 0.dp) {
            SettingsRow(
                title = stringResource(R.string.choose_file),
                reserveIconSpace = false,
                onClick = chooseFile,
                modifier = Modifier.testTag("backup-choose-file"),
            )
        }
    } else {
        val source = if (file.source == BackupSource.SYMFONIUM) "Symfonium" else "Aria"
        BackupNotice(
            stringResource(R.string.backup_validated_source, source),
            Modifier.testTag("backup-validated-file"),
        )
        BackupComponentSelection(file.available, state.selectedMask, transfer::select, state.busy, file)
        val selected = BackupComponent.selection(state.selectedMask).intersect(file.available)
        if (state.canOfferAmsSearch) {
            val label = stringResource(R.string.backup_restore_ams_search)
            SettingsGroup(topSpacing = 0.dp) {
                SettingsRow(
                    title = label,
                    enabled = !state.busy,
                    reserveIconSpace = false,
                    trailing = {
                        Switch(
                            checked = state.searchUnknownAmsReleases,
                            onCheckedChange = transfer::selectAmsSearch,
                            enabled = !state.busy,
                            colors = appleSettingsSwitchColors(),
                            modifier = Modifier.testTag("backup-restore-ams-search")
                                .semantics { contentDescription = label },
                        )
                    },
                )
            }
        }
        val replacesData = selected.any { it.replacesData }
        BackupAction(
            label = stringResource(R.string.backup_restore_title),
            enabled = selected.isNotEmpty() && !state.busy,
            onClick = { if (replacesData) confirmRestore = true else transfer.restore() },
            tag = "backup-restore-confirm",
        )
        if (confirmRestore && replacesData && !state.busy) {
            val fallbackHaze = remember { HazeState() }
            NativeAlertHost(onDismiss = { confirmRestore = false }) {
                ConfirmationAlert(
                    hazeState = LocalNeutralOverlayHazeState.current ?: fallbackHaze,
                    title = stringResource(R.string.backup_restore_title),
                    description = stringResource(R.string.backup_restore_replace_warning),
                    confirmLabel = stringResource(R.string.backup_restore_title),
                    destructive = true,
                    onConfirm = {
                        confirmRestore = false
                        transfer.restore()
                    },
                    onDismiss = { confirmRestore = false },
                )
            }
        }
    }
}

@Composable
private fun AutomaticBackupConfiguration(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedMask by rememberSaveable {
        mutableStateOf(AutomaticBackup.state(context).selected.fold(0) { mask, component -> mask or component.bit })
    }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }

    BackupComponentSelection(BackupComponent.all, selectedMask, { selectedMask = it }, saving)
    val selected = BackupComponent.selection(selectedMask)
    if (saveFailed) BackupNotice(stringResource(R.string.backup_auto_config_error))
    BackupAction(
        label = stringResource(R.string.save),
        enabled = selected.isNotEmpty() && !saving,
        onClick = {
            if (selected.isNotEmpty() && !saving) {
                saving = true
                saveFailed = false
                scope.launch {
                    try {
                        if (AutomaticBackup.setSelection(context, selected)) onClose()
                        else saveFailed = true
                    } finally {
                        saving = false
                    }
                }
            }
        },
        tag = "backup-auto-save-selection",
    )
    TextButton(
        onClick = onClose,
        enabled = !saving,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("backup-auto-cancel-selection"),
    ) {
        Text(stringResource(R.string.cancel))
    }
}

@Composable
private fun AutomaticBackupSettings(onConfigure: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var auto by remember(context) { mutableStateOf(AutomaticBackup.state(context)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var frequencyPicker by remember { mutableStateOf(false) }
    val prefs = remember(context) { AutomaticBackup.preferences(context) }
    DisposableEffect(prefs, lifecycle) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> auto = AutomaticBackup.state(context) }
        val resume = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) auto = AutomaticBackup.state(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        lifecycle.addObserver(resume)
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            lifecycle.removeObserver(resume)
        }
    }
    fun changeAutomatic(action: suspend () -> Boolean) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (!action()) error = R.string.backup_auto_config_error
            } finally {
                auto = AutomaticBackup.state(context)
                busy = false
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) changeAutomatic { AutomaticBackup.selectDirectory(context, uri) }
    }
    val directoryName = auto.directory?.let { uri ->
        runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':') }
            .getOrNull()?.takeIf(String::isNotBlank)
    }
    val folderLabel = when {
        auto.directory == null -> stringResource(R.string.backup_auto_no_folder)
        !auto.grantValid -> stringResource(R.string.backup_auto_folder_revoked)
        else -> directoryName ?: stringResource(R.string.backup_auto_folder_selected)
    }

    val automaticLabel = stringResource(R.string.backup_automatic)
    val lastBackup = if (auto.lastSuccess > 0L) {
        val completed = Date(auto.lastSuccess)
        stringResource(
            R.string.backup_auto_last_success_at,
            DateFormat.getDateFormat(context).format(completed),
            DateFormat.getTimeFormat(context).format(completed),
        )
    } else stringResource(R.string.backup_auto_no_success)
    SettingsGroup {
        SettingsRow(
            icon = Icons.Rounded.Folder,
            title = stringResource(R.string.backup_auto_folder),
            subtitle = folderLabel,
            enabled = !busy,
            onClick = { folderPicker.launch(auto.directory) },
            modifier = Modifier.testTag("backup-auto-folder"),
        )
        RowDivider()
        SettingsRow(
            title = automaticLabel,
            subtitle = lastBackup,
            enabled = !busy,
            onClick = onConfigure,
            modifier = Modifier.testTag("backup-auto-configure-route"),
            trailing = {
                Switch(
                    checked = auto.enabled, enabled = !busy,
                    onCheckedChange = { enabled ->
                        if (enabled && !auto.grantValid) error = R.string.backup_auto_choose_folder_first
                        else changeAutomatic { AutomaticBackup.setEnabled(context, enabled) }
                    },
                    colors = appleSettingsSwitchColors(),
                    modifier = Modifier.testTag("backup-auto-toggle").semantics { contentDescription = automaticLabel },
                )
            },
        )
        if (auto.enabled) {
            RowDivider()
            SettingsRow(
                icon = Icons.Rounded.History,
                title = stringResource(R.string.backup_auto_frequency),
                value = stringResource(frequencyLabel(auto.frequency)),
                enabled = !busy,
                onClick = { frequencyPicker = true },
                modifier = Modifier.testTag("backup-auto-frequency"),
            )
        }
    }
    error?.let { BackupNotice(stringResource(it)) }

    if (frequencyPicker && auto.enabled) {
        val options = AutomaticBackup.frequencies
        val labels = options.associateWith { stringResource(frequencyLabel(it)) }
        val fallbackHaze = remember { HazeState() }
        NativeAlertHost(onDismiss = { frequencyPicker = false }) {
            ChoiceAlert(
                hazeState = LocalNeutralOverlayHazeState.current ?: fallbackHaze,
                title = stringResource(R.string.backup_auto_frequency),
                message = null,
                options = options,
                selected = auto.frequency,
                label = { labels.getValue(it) },
                onSelect = { hours ->
                    frequencyPicker = false
                    changeAutomatic { AutomaticBackup.setFrequency(context, hours) }
                },
                onDismiss = { frequencyPicker = false },
            )
        }
    }
}

@StringRes
private fun frequencyLabel(hours: Int): Int = when (hours) {
    12 -> R.string.backup_every_12_hours
    168 -> R.string.backup_every_week
    else -> R.string.backup_every_day
}

@StringRes
private fun BackupComponent.label(): Int = when (this) {
    BackupComponent.PLAYLISTS -> R.string.backup_component_portable_playlists
    BackupComponent.RATINGS -> R.string.backup_component_ratings
    BackupComponent.REPEATS -> R.string.backup_component_repeats
    BackupComponent.SKIPS -> R.string.backup_component_skips
    BackupComponent.APPEARANCE -> R.string.appearance
    BackupComponent.PLAYBACK -> R.string.playback
    BackupComponent.DOWNLOADS -> R.string.downloads
}

@Composable
internal fun BackupComponentSelection(
    available: Set<BackupComponent>,
    selectedMask: Int,
    onSelection: (Int) -> Unit,
    busy: Boolean = false,
    preview: PreparedBackup? = null,
) {
    val groups = listOf(
        R.string.backup_component_library to listOf(
            BackupComponent.PLAYLISTS, BackupComponent.RATINGS, BackupComponent.REPEATS, BackupComponent.SKIPS,
        ),
        R.string.backup_component_settings_group to listOf(
            BackupComponent.APPEARANCE, BackupComponent.PLAYBACK, BackupComponent.DOWNLOADS,
        ),
    )
    groups.forEach { (header, components) ->
        val visible = components.filter { it in available }
        if (visible.isNotEmpty()) SettingsGroup(header = stringResource(header)) {
            visible.forEachIndexed { index, component ->
                if (index > 0) RowDivider()
                val title = stringResource(component.label())
                SettingsRow(
                    title = title,
                    subtitle = preview?.let { stringResource(R.string.backup_component_count, it.count(component)) },
                    enabled = !busy,
                    reserveIconSpace = false,
                    trailing = {
                        Switch(
                            checked = selectedMask and component.bit != 0, enabled = !busy,
                            onCheckedChange = { checked ->
                                onSelection(if (checked) selectedMask or component.bit else selectedMask and component.bit.inv())
                            },
                            colors = appleSettingsSwitchColors(),
                            modifier = Modifier.semantics { contentDescription = title },
                        )
                    },
                    modifier = Modifier.testTag("backup-component-${component.name}"),
                )
            }
        }
    }
}

@Composable
internal fun BackupTransferProgress(
    progress: BackupProgress<BackupComponent>,
    restore: BackupCenter.RestoreSummary? = null,
    amsRestoreProgress: AmsRestoreSearchProgress? = null,
    onStopAmsSearch: (() -> Unit)? = null,
    amsSearchStopRequested: Boolean = false,
    onDone: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val amber = ariaAccentColor()
    val success = if (scheme.surface.luminance() < .5f) Color(0xFF56D77D) else Color(0xFF157A37)
    val outcome = progress.outcome
    val stateLabel = stringResource(when (outcome) {
        BackupOutcome.SUCCESS -> R.string.done
        BackupOutcome.FAILURE -> R.string.backup_item_failure
        null -> R.string.backup_processing
    })
    val percent = stringResource(R.string.backup_progress_percent, progress.percent)
    val fraction = if (progress.items.isEmpty()) 0f else progress.successes.toFloat() / progress.items.size
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp).testTag("backup-progress-summary")
            .semantics(mergeDescendants = true) {
                stateDescription = stateLabel
                if (outcome == null) progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                else liveRegion = LiveRegionMode.Polite
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.size(124.dp).testTag("backup-progress-ring"),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxSize().clearAndSetSemantics {},
                color = amber, strokeWidth = 8.dp,
                trackColor = scheme.surfaceVariant,
            )
            when (outcome) {
                BackupOutcome.SUCCESS -> Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(42.dp).testTag("backup-result-success"),
                    tint = success,
                )
                BackupOutcome.FAILURE -> Icon(
                    Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(42.dp).testTag("backup-result-failure"),
                    tint = scheme.error,
                )
                null -> Text(
                    text = percent,
                    color = scheme.onSurface,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.testTag("backup-progress-percent"),
                )
            }
        }
        if (outcome != null) {
            Text(
                text = percent,
                color = scheme.onSurface,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(top = 8.dp).testTag("backup-progress-percent"),
            )
        }
    }
    SettingsGroup(topSpacing = 0.dp) {
        progress.items.entries.forEachIndexed { index, (component, state) ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = ROW_INSET),
                    thickness = 0.5.dp,
                    color = scheme.outline,
                )
            }
            val itemLabel = stringResource(when (state) {
                BackupItemState.WAITING -> R.string.backup_item_waiting
                BackupItemState.RUNNING -> R.string.backup_processing
                BackupItemState.SUCCEEDED -> R.string.done
                BackupItemState.FAILED -> R.string.backup_item_failure
            })
            BackupProgressRow(
                title = stringResource(component.label()),
                status = itemLabel,
                failed = state == BackupItemState.FAILED,
                modifier = Modifier.testTag("backup-status-${component.name}"),
            )
        }
    }
    if (!progress.finished && progress.items[BackupComponent.RATINGS] == BackupItemState.RUNNING) {
        amsRestoreProgress?.takeIf { it.total > 0 && it.checked in 0..it.total }?.let { counts ->
            BackupNotice(
                stringResource(R.string.backup_restore_ams_progress, counts.checked, counts.total),
                Modifier.testTag("backup-restore-ams-progress"),
            )
            if (onStopAmsSearch != null) {
                TextButton(
                    onClick = onStopAmsSearch,
                    enabled = !amsSearchStopRequested,
                    modifier = Modifier.testTag("backup-stop-ams-search"),
                ) { Text(stringResource(R.string.backup_stop_ams_search)) }
            }
        }
    }
    if (progress.finished) {
        restore?.ratingSummary?.let { ratings ->
            if (ratings.catalogPending + ratings.catalogLinked + ratings.catalogProtected + ratings.catalogPreviouslyResolved > 0) {
                BackupNotice(stringResource(R.string.backup_restore_catalog_result, ratings.catalogLinked, ratings.catalogPending))
            } else if (ratings.imported == 0 && ratings.unchanged == 0 && ratings.conflicts == 0 && ratings.unmatched > 0)
                BackupNotice(stringResource(R.string.backup_restore_no_ratings_matched))
        }
        BackupAction(stringResource(R.string.backup_finish), enabled = true, onClick = onDone, tag = "backup-done")
    }
}

@Composable
private fun BackupProgressRow(title: String, status: String, failed: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyMedium
    Layout(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            .padding(horizontal = ROW_INSET, vertical = 12.dp),
        content = {
            Text(title, style = style, color = colors.onSurface)
            Text(status, style = style, color = if (failed) colors.error else colors.onSurfaceVariant)
        },
    ) { measurables, constraints ->
        // Measure both with the whole available width so larger fonts and longer
        // localizations stack rather than ellipsize either label.
        val textConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val name = measurables[0].measure(textConstraints)
        val state = measurables[1].measure(textConstraints)
        val inlineWidth = name.width + 12.dp.roundToPx() + state.width
        val width = inlineWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        // Keep labels on separate lines in narrow cards and at accessibility font sizes,
        // even when this particular translation would just fit on one line.
        val stacked = width <= 160.dp.roundToPx() || fontScale >= 1.5f || inlineWidth > width
        val nameBaseline = name[FirstBaseline].takeUnless { it == AlignmentLine.Unspecified } ?: 0
        val stateBaseline = state[FirstBaseline].takeUnless { it == AlignmentLine.Unspecified } ?: 0
        val nameY = if (stacked) 0 else (stateBaseline - nameBaseline).coerceAtLeast(0)
        val stateY = if (stacked) name.height + 4.dp.roundToPx() else (nameBaseline - stateBaseline).coerceAtLeast(0)
        val height = maxOf(nameY + name.height, stateY + state.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            name.placeRelative(x = 0, y = nameY)
            state.placeRelative(x = if (stacked) 0 else width - state.width, y = stateY)
        }
    }
}

@Composable
private fun BackupNotice(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 20.dp, vertical = 12.dp))
}

@Composable
private fun BackupAction(label: String, enabled: Boolean, onClick: () -> Unit, tag: String) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = applePrimaryButtonColors(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp).testTag(tag),
    ) {
        Text(label, modifier = Modifier.padding(vertical = 6.dp))
    }
}
