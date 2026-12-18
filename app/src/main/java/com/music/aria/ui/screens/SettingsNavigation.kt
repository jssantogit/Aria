package com.music.aria.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Brightness4
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Text
import com.music.aria.ui.components.NativeInlineTextAction
import com.music.aria.ui.components.NativePageHeaderMetrics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.music.aria.R

/**
 * Navigation destinations for the existing Android settings groups.
 * This is presentation-only: preferences continue to be owned by AppSettings.
 */
internal enum class SettingsSection(@StringRes val titleRes: Int, val icon: ImageVector, @StringRes val subtitleRes: Int) {
    ACCOUNT(R.string.account_integrations, Icons.Rounded.Person, R.string.settings_nav_desc_account),
    SOURCES(R.string.providers_settings, Icons.Rounded.Extension, R.string.settings_nav_desc_sources),
    AUDIO_QUALITY(R.string.audio_quality, Icons.Rounded.GraphicEq, R.string.settings_nav_desc_audio),
    PLAYBACK(R.string.playback, Icons.Rounded.PlaylistPlay, R.string.settings_nav_desc_playback),
    LOCAL_MUSIC(R.string.local_music, Icons.Rounded.LibraryMusic, R.string.settings_nav_desc_local),
    APPEARANCE(R.string.appearance, Icons.Rounded.Brightness4, R.string.settings_nav_desc_appearance),
    LYRICS(R.string.settings_nav_lyrics, Icons.AutoMirrored.Rounded.Notes, R.string.settings_nav_desc_lyrics),
    DOWNLOADS(R.string.downloads, Icons.Rounded.Download, R.string.settings_nav_desc_downloads),
    STORAGE(R.string.storage, Icons.Rounded.Storage, R.string.settings_nav_desc_storage),
    YOUR_DATA(R.string.your_data, Icons.Rounded.Folder, R.string.settings_nav_desc_data),
    BACKUP(R.string.backup_center_title, Icons.Rounded.Storage, R.string.backup_center_subtitle),
    BACKUP_CREATE(R.string.backup_create_title, Icons.Rounded.Storage, R.string.backup_create_subtitle),
    BACKUP_RESTORE(R.string.backup_restore_title, Icons.Rounded.Storage, R.string.backup_restore_subtitle),
    BACKUP_AUTOMATIC_CONFIG(R.string.backup_auto_configure_title, Icons.Rounded.Storage, R.string.backup_center_subtitle),
    PERFORMANCE(R.string.performance, Icons.Rounded.BarChart, R.string.settings_nav_desc_performance),
    MISCELLANEOUS(R.string.settings_nav_controls, Icons.Rounded.Tune, R.string.settings_nav_desc_misc),
    LANGUAGE(R.string.language, Icons.Rounded.Language, R.string.settings_nav_desc_language),
    ADVANCED(R.string.settings_nav_advanced, Icons.Rounded.Extension, R.string.settings_nav_desc_advanced),
    ABOUT(R.string.settings_nav_about, Icons.Rounded.Info, R.string.settings_nav_desc_about),
}

/**
 * Category pages already have a prominent page title. A second group caption
 * would redundantly repeat the same category; global search still needs labels
 * to distinguish hits from different destinations.
 */
internal fun settingsGroupCaption(isSearchResult: Boolean, groupCaption: String?): String? =
    if (isSearchResult) groupCaption else null

internal data class SettingsSectionGroup(
    @StringRes val titleRes: Int,
    val sections: List<SettingsSection>,
)

/** Every accessible group occurs once. No parallel registry of preference state. */
internal object SettingsNavigation {
    // Keep legacy enum values for old saved navigation state, but neither the
    // home screen nor global Settings search exposes these retired destinations.
    val hiddenSections: Set<SettingsSection> = setOf(
        SettingsSection.ACCOUNT,
        SettingsSection.AUDIO_QUALITY,
        SettingsSection.LOCAL_MUSIC,
    )

    val nestedSections = setOf(
        SettingsSection.BACKUP, SettingsSection.BACKUP_CREATE, SettingsSection.BACKUP_RESTORE,
        SettingsSection.BACKUP_AUTOMATIC_CONFIG,
    )

    fun parent(section: SettingsSection?): SettingsSection? = when (section) {
        SettingsSection.BACKUP -> SettingsSection.YOUR_DATA
        SettingsSection.BACKUP_CREATE, SettingsSection.BACKUP_RESTORE,
        SettingsSection.BACKUP_AUTOMATIC_CONFIG -> SettingsSection.BACKUP
        else -> null
    }

    val groups = listOf(
        SettingsSectionGroup(
            R.string.settings_nav_group_music,
            listOf(
                SettingsSection.SOURCES,
                SettingsSection.PLAYBACK,
                SettingsSection.MISCELLANEOUS,
            ),
        ),
        SettingsSectionGroup(
            R.string.settings_nav_group_experience,
            listOf(SettingsSection.APPEARANCE, SettingsSection.LYRICS, SettingsSection.LANGUAGE),
        ),
        SettingsSectionGroup(
            R.string.settings_nav_group_data,
            listOf(SettingsSection.DOWNLOADS, SettingsSection.STORAGE, SettingsSection.YOUR_DATA),
        ),
        SettingsSectionGroup(
            R.string.settings_nav_group_system,
            listOf(
                SettingsSection.PERFORMANCE,
                SettingsSection.ADVANCED,
            ),
        ),
        SettingsSectionGroup(R.string.settings_nav_group_about, listOf(SettingsSection.ABOUT)),
    )
}

@Composable
internal fun SettingsHome(
    onSelect: (SettingsSection) -> Unit,
    onListenTogether: (() -> Unit)? = null,
) {
    SettingsNavigation.groups.forEach { group ->
        val visible = group.sections
        if (visible.isNotEmpty()) {
            SettingsGroup(header = stringResource(group.titleRes)) {
                visible.forEachIndexed { index, section ->
                    if (index > 0) RowDivider()
                    SettingsCategoryRow(
                        icon = section.icon,
                        title = stringResource(section.titleRes),
                        subtitle = stringResource(section.subtitleRes),
                        onClick = { onSelect(section) },
                        testTag = "settings-category-${section.name}",
                    )
                }
            }
        }
    }
}

/**
 * Root-only presentation: the small icon tile borrows the app's existing colors.
 * Detail pages retain their original SettingsRow controls and behavior.
 */
@Composable
private fun SettingsCategoryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
) {
    // Reuse the native row from the Settings detail pages. The previous
    // 42dp icon-tile/chevron implementation duplicated an entire row
    // language and diverged from the rest of BitChord.
    SettingsRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        reserveIconSpace = false,
        minHeight = 64.dp,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
internal fun SettingsSearchDestination(
    section: SettingsSection,
    title: String,
    onNavigate: (SettingsSection, String) -> Unit,
) {
    SettingsRow(
        icon = section.icon,
        title = title,
        subtitle = stringResource(section.titleRes),
        onClick = { onNavigate(section, title) },
    )
}

@Composable
internal fun SettingsDetailHeader(
    section: SettingsSection,
    filteredQuery: String,
    onClearFilter: () -> Unit,
) {
    // MainActivity owns the floating top-bar back button for both hierarchy levels.
    // Rendering another arrow here would duplicate that navigation control.
    Text(
        text = stringResource(section.titleRes),
        // The global Back circle occupies the previous title band.
        // Match Library category headings rather than drawing behind it.
        style = MaterialTheme.typography.headlineLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(
            start = 32.dp,
            end = 20.dp,
            top = NativePageHeaderMetrics.settingsPushedTitleTopPadding,
            bottom = 14.dp,
        ).testTag("native-settings-detail-title"),
    )
    if (filteredQuery.isNotBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_nav_filtered, filteredQuery),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            NativeInlineTextAction(
                label = stringResource(R.string.settings_nav_show_all),
                onClick = onClearFilter,
                tag = "settings-show-all-action",
            )
        }
    }
}
