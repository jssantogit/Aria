package com.music.aria.ui.screens

import android.content.SharedPreferences
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.music.aria.R
import com.music.aria.data.stats.AutomaticBackup
import com.music.aria.data.stats.BackupCenter
import com.music.aria.data.stats.BackupComponent
import com.music.aria.data.stats.BackupSource
import com.music.aria.data.stats.PreparedBackup
import com.music.aria.ui.components.ConfirmationAlert
import com.music.aria.ui.components.ChoiceAlert
import com.music.aria.ui.components.LocalNeutralOverlayHazeState
import dev.chrisbanes.haze.HazeState
import com.music.aria.ui.components.NativeAlertHost
import com.music.aria.ui.components.applePrimaryButtonColors
import com.music.aria.ui.components.appleSettingsSwitchColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Lives in the same Settings column and top-bar route as the other Aria pages. */
@Composable
internal fun BackupSettingsContent(section: SettingsSection, navigate: (SettingsSection?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var createMask by rememberSaveable { mutableStateOf(BackupComponent.allMask) }
    var restoreMask by rememberSaveable { mutableStateOf(0) }
    var prepared by remember { mutableStateOf<PreparedBackup?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf(false) }
    var frequencyPicker by remember { mutableStateOf(false) }
    var auto by remember(context) { mutableStateOf(AutomaticBackup.state(context)) }
    val prefs = remember(context) { AutomaticBackup.preferences(context) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            auto = AutomaticBackup.state(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val createPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val selected = BackupComponent.selection(createMask)
        if (uri == null || busy || selected.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        status = null
        scope.launch {
            try {
                status = BackupCenter.create(context, selected, uri).fold(
                    onSuccess = { context.getString(R.string.backup_created, it) },
                    onFailure = { context.getString(R.string.export_failed, it.message ?: context.getString(R.string.unknown_error)) },
                )
            } finally { busy = false }
        }
    }
    val restorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        status = null
        prepared = null
        restoreMask = 0
        scope.launch {
            try {
                BackupCenter.prepare(context, uri).fold(
                    onSuccess = { file ->
                        prepared = file
                        restoreMask = file.available.fold(0) { mask, component -> mask or component.bit }
                        navigate(SettingsSection.BACKUP_RESTORE)
                    },
                    onFailure = { status = context.getString(R.string.import_failed, it.message ?: context.getString(R.string.unknown_error)) },
                )
            } finally { busy = false }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val ok = AutomaticBackup.selectDirectory(context, uri)
                auto = AutomaticBackup.state(context)
                status = if (ok) null else context.getString(R.string.backup_auto_config_error)
            } finally { busy = false }
        }
    }

    fun openRestore() {
        restorePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
    }

    when (section) {
        SettingsSection.BACKUP -> {
            SettingsGroup(topSpacing = 0.dp) {
                SettingsRow(
                    icon = Icons.Rounded.FileUpload,
                    title = stringResource(R.string.backup_create_title),
                    subtitle = stringResource(R.string.backup_create_subtitle),
                    enabled = !busy,
                    onClick = {
                        createMask = BackupComponent.allMask
                        status = null
                        navigate(SettingsSection.BACKUP_CREATE)
                    },
                    modifier = Modifier.testTag("backup-create-route"),
                )
                RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.FileDownload,
                    title = stringResource(R.string.backup_restore_title),
                    subtitle = stringResource(R.string.backup_restore_subtitle),
                    enabled = !busy,
                    onClick = ::openRestore,
                    modifier = Modifier.testTag("backup-restore-file"),
                )
            }
            val directoryName = auto.directory?.let { uri ->
                runCatching { DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/') }.getOrNull()
            }
            val directoryDescription = when {
                auto.directory == null -> stringResource(R.string.backup_auto_no_folder)
                !auto.grantValid -> stringResource(R.string.backup_auto_folder_revoked)
                else -> directoryName ?: stringResource(R.string.backup_auto_folder_selected)
            }
            SettingsGroup(
                header = stringResource(R.string.backup_automatic),
                footer = stringResource(R.string.backup_auto_explanation),
            ) {
                SettingsRow(
                    icon = Icons.Rounded.Folder,
                    title = stringResource(R.string.backup_auto_folder),
                    subtitle = directoryDescription,
                    enabled = !busy,
                    onClick = { folderPicker.launch(auto.directory) },
                    modifier = Modifier.testTag("backup-auto-folder"),
                )
                RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.History,
                    title = stringResource(R.string.backup_auto_frequency),
                    subtitle = frequencyLabel(auto.hours),
                    enabled = !busy,
                    onClick = { frequencyPicker = true },
                    modifier = Modifier.testTag("backup-auto-frequency"),
                )
                RowDivider()
                SettingsRow(
                    title = stringResource(R.string.backup_auto_last_success),
                    subtitle = if (auto.lastSuccess == 0L) stringResource(R.string.backup_never)
                    else DateFormat.getDateTimeInstance().format(Date(auto.lastSuccess)),
                    reserveIconSpace = false,
                )
                if (auto.failed) {
                    RowDivider()
                    SettingsRow(
                        title = stringResource(R.string.backup_auto_failed),
                        subtitle = stringResource(R.string.backup_auto_failed_subtitle),
                        reserveIconSpace = false,
                    )
                }
            }
            Text(
                stringResource(R.string.backup_privacy_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        SettingsSection.BACKUP_CREATE -> {
            BackupComponentSelection(
                available = BackupComponent.all,
                selectedMask = createMask,
                onSelection = { createMask = it },
                busy = busy,
            )
            BackupAction(
                label = stringResource(R.string.backup_create_title),
                enabled = !busy && BackupComponent.selection(createMask).isNotEmpty(),
                onClick = { createPicker.launch(BackupCenter.suggestedName()) },
                tag = "backup-create-confirm",
            )
        }
        SettingsSection.BACKUP_RESTORE -> {
            val file = prepared
            if (file == null) {
                // Rotation/process death can discard a parsed file. Never restore
                // from saved selection alone; ask for the document again.
                SettingsGroup(topSpacing = 0.dp) {
                    SettingsRow(
                        title = stringResource(R.string.choose_file),
                        subtitle = stringResource(R.string.backup_restore_subtitle),
                        enabled = !busy,
                        onClick = ::openRestore,
                        reserveIconSpace = false,
                    )
                }
            } else {
                val source = if (file.source == BackupSource.SYMFONIUM) "Symfonium" else "Aria"
                Text(
                    stringResource(R.string.backup_validated_source, source),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("backup-validated-file"),
                )
                BackupComponentSelection(
                    available = file.available,
                    selectedMask = restoreMask,
                    onSelection = { restoreMask = it },
                    busy = busy,
                    preview = file,
                )
                BackupAction(
                    label = stringResource(R.string.backup_restore_title),
                    enabled = !busy && BackupComponent.selection(restoreMask).isNotEmpty(),
                    onClick = { confirmRestore = true },
                    tag = "backup-restore-confirm",
                )
            }
        }
        else -> Unit
    }

    val feedback = if (busy) stringResource(R.string.backup_processing) else status
    feedback?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).testTag("backup-feedback"))
    }

    if (frequencyPicker) {
        val options = if (auto.grantValid) AutomaticBackup.frequencies else listOf(0)
        val labels = mapOf(
            0 to stringResource(R.string.backup_auto_off),
            12 to stringResource(R.string.backup_every_12_hours),
            24 to stringResource(R.string.backup_every_day),
            168 to stringResource(R.string.backup_every_week),
        )
        val fallbackHaze = remember { HazeState() }
        NativeAlertHost(onDismiss = { frequencyPicker = false }) {
            ChoiceAlert(
                hazeState = LocalNeutralOverlayHazeState.current ?: fallbackHaze,
                title = stringResource(R.string.backup_auto_frequency),
                message = if (auto.grantValid) null else stringResource(R.string.backup_auto_choose_folder_first),
                options = options,
                selected = auto.hours,
                label = { labels.getValue(it) },
                onSelect = { hours ->
                    frequencyPicker = false
                    busy = true
                    scope.launch {
                        try {
                            val ok = AutomaticBackup.setFrequency(context, hours)
                            auto = AutomaticBackup.state(context)
                            status = if (ok) null else context.getString(R.string.backup_auto_config_error)
                        } finally { busy = false }
                    }
                },
                onDismiss = { frequencyPicker = false },
            )
        }
    }

    if (confirmRestore) {
        val file = prepared
        val selected = BackupComponent.selection(restoreMask)
        if (file != null && selected.isNotEmpty()) {
            val replacesData = selected.any { it != BackupComponent.RATINGS }
            NativeAlertHost(onDismiss = { confirmRestore = false }) {
                ConfirmationAlert(
                    hazeState = null,
                    title = stringResource(R.string.backup_restore_title),
                    description = stringResource(if (replacesData) R.string.backup_restore_replace_warning else R.string.backup_restore_ratings_warning),
                    confirmLabel = stringResource(R.string.backup_restore_title),
                    destructive = replacesData,
                    onConfirm = {
                        confirmRestore = false
                        busy = true
                        scope.launch {
                            try {
                                val result = BackupCenter.restore(context, file, selected)
                                val catalogPrepared = result.ratingSummary?.let {
                                    it.catalogPrepared + it.catalogAlreadyPrepared
                                } ?: 0
                                val noRatingsMatched = result.ratingSummary?.let {
                                    it.imported == 0 && it.unchanged == 0 && it.conflicts == 0 && it.unmatched > 0
                                } == true && catalogPrepared == 0
                                val message = if (noRatingsMatched)
                                    context.getString(R.string.backup_restore_no_ratings_matched)
                                else context.getString(R.string.backup_restore_result, result.restored.size, result.failures.size)
                                val ratings = result.ratingSummary?.let {
                                    val summary = context.getString(
                                        R.string.ratings_import_success, it.imported, it.unchanged, it.conflicts, it.unmatched,
                                    )
                                    if (catalogPrepared > 0) "${context.getString(R.string.local_music)}: $summary" else summary
                                }
                                val catalog = if (catalogPrepared > 0) context.getString(
                                    R.string.backup_restore_catalog_prepared, catalogPrepared,
                                ) else null
                                status = listOfNotNull(message, catalog, ratings).joinToString("\n")
                                prepared = null
                                restoreMask = 0
                                navigate(SettingsSection.BACKUP)
                            } finally { busy = false }
                        }
                    },
                    onDismiss = { confirmRestore = false },
                )
            }
        }
    }
}

@Composable
private fun frequencyLabel(hours: Int): String = when (hours) {
    12 -> stringResource(R.string.backup_every_12_hours)
    24 -> stringResource(R.string.backup_every_day)
    168 -> stringResource(R.string.backup_every_week)
    else -> stringResource(R.string.backup_auto_off)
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
        R.string.backup_component_library to listOf(BackupComponent.RATINGS, BackupComponent.REPLAY),
        R.string.backup_component_settings_group to listOf(BackupComponent.SETTINGS),
    )
    groups.forEach { (header, components) ->
        val visible = components.filter { it in available }
        if (visible.isNotEmpty()) SettingsGroup(header = stringResource(header)) {
            visible.forEachIndexed { index, component ->
                if (index > 0) RowDivider()
                val (title, description) = when (component) {
                    BackupComponent.RATINGS -> R.string.backup_component_ratings to R.string.backup_component_ratings_desc
                    BackupComponent.REPLAY -> R.string.backup_component_replay to R.string.backup_component_replay_desc
                    BackupComponent.SETTINGS -> R.string.backup_component_settings to R.string.backup_component_settings_desc
                }
                val checked = selectedMask and component.bit != 0
                SettingsRow(
                    title = stringResource(title),
                    subtitle = if (preview == null) stringResource(description)
                    else stringResource(R.string.backup_component_count, preview.count(component)),
                    enabled = !busy,
                    reserveIconSpace = false,
                    onClick = { onSelection(selectedMask xor component.bit) },
                    trailing = {
                        Switch(checked = checked, enabled = !busy,
                            onCheckedChange = { picked ->
                                onSelection(if (picked) selectedMask or component.bit else selectedMask and component.bit.inv())
                            }, colors = appleSettingsSwitchColors())
                    },
                    modifier = Modifier.testTag("backup-component-${component.name}"),
                )
            }
        }
    }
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
