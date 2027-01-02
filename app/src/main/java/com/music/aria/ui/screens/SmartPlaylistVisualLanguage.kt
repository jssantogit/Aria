package com.music.aria.ui.screens

import androidx.compose.ui.graphics.luminance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.music.aria.ui.components.PillTextField
import com.music.aria.ui.components.NativeInlineTextAction
import com.music.aria.ui.components.CoverPlaceholder
import com.music.aria.ui.components.ArtworkPageBackButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import com.music.aria.ui.icons.PlaylistEditorIcons
import com.music.aria.ui.theme.appleMusicKeyColor
import com.music.aria.ui.theme.ariaOnAccentColor
import com.music.aria.ui.theme.appleSelectionAccentColor
import com.music.aria.ui.theme.themeArtworkPalette

/**
 * The wizard borrows established Settings/Detail components. It is a workflow
 * composed from native controls, not a second Material3 design language.
 */
/**
 * Navigation for saved filters/playlists is composed entirely from existing
 * BitChord chrome: native floating back, text actions and Settings segments.
 */
@Composable
internal fun PlaylistManagerChrome(
    onBack: () -> Unit,
    onCreateFilter: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = com.music.aria.ui.components.PAGE_GUTTER)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkPageBackButton(onClick = onBack, hazeState = null)
            CircleIconButton(
                icon = PlaylistEditorIcons.Add,
                contentDescription = "Criar filtro",
                onClick = onCreateFilter,
                size = 40.dp,
            )
        }
        Text(
            "Seus filtros",
            modifier = Modifier.testTag("playlist-manager-large-title"),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/**
 * Library-style empty state for collections. A non-clickable SettingsRow looked
 * like a broken preference and left the page without a visual focal point.
 * Keeping this outside a card also avoids suggesting that the empty state
 * itself can be tapped.
 */
@Composable
internal fun PlaylistManagerEmptyState(
    title: String,
    message: String,
    icon: ImageVector,
) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(top = 72.dp, bottom = 48.dp, start = 20.dp, end = 20.dp)
            .testTag("playlist-manager-empty-state"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(60.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun PlaylistWizardSecondaryAction(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(GroupShape)
            .background(ink.copy(alpha = if (enabled) 0.055f else 0.025f))
            .border(1.dp, ink.copy(alpha = if (enabled) 0.13f else 0.06f), GroupShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("playlist-wizard-secondary-button"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = ink.copy(alpha = if (enabled) 1f else 0.40f),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/**
 * Playlist-specific wrapper keeps existing test tags/callers while delegating
 * its visual language to the shared BitChord inline action.
 */
@Composable
internal fun PlaylistWizardInlineAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    subdued: Boolean = false,
    destructive: Boolean = false,
) {
    NativeInlineTextAction(
        label = label,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        subdued = subdued,
        destructive = destructive,
        tag = "playlist-wizard-inline-action",
    )
}

/** Secondary actions belong to the footer, but must not compete with Save. */
@Composable
internal fun PlaylistWizardTextAction(
    label: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth().testTag("playlist-wizard-text-action")) {
        PlaylistWizardInlineAction(
            label = label,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            subdued = !destructive,
            destructive = destructive,
        )
    }
}

/** Compact variant of the same neutral outlined action for sheets and row tools. */
@Composable
internal fun PlaylistWizardCompactAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val shape = if (icon == null) GroupShape else CircleShape
    val bounds = if (icon == null) modifier.heightIn(min = 42.dp)
        else modifier.size(40.dp)
    Row(
        modifier = bounds
            .clip(shape)
            .background(ink.copy(alpha = if (enabled) 0.055f else 0.025f))
            .border(1.dp, ink.copy(alpha = if (enabled) 0.13f else 0.06f), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(
                horizontal = if (icon == null) 16.dp else 0.dp,
                vertical = if (icon == null) 10.dp else 0.dp,
            )
            .testTag(
                if (icon == null) "playlist-wizard-native-compact-action"
                else "playlist-editor-icon-action",
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(20.dp),
                tint = ink.copy(alpha = if (enabled) 1f else 0.40f),
            )
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = ink.copy(alpha = if (enabled) 1f else 0.40f),
            )
        }
    }
}

@Composable
internal fun PlaylistWizardPrimaryAction(
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(25.dp))
            .background(
                if (enabled) appleMusicKeyColor()
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("playlist-wizard-primary-action"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) ariaOnAccentColor() else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Input contrast is shared by all wizard fields, including those nested
 * inside SettingsGroupSurface. "emphasized" is a real visual contract, not
 * a dormant flag: labels, resting border and fill must all gain hierarchy. */
internal data class PlaylistWizardFieldVisuals(
    val fill: Color,
    val stroke: Color,
    val label: Color,
    val width: Dp,
)

internal fun playlistWizardFieldVisuals(
    emphasized: Boolean,
    focused: Boolean,
    invalid: Boolean,
    surface: Color,
    onSurface: Color,
    outline: Color,
    key: Color,
    error: Color,
): PlaylistWizardFieldVisuals = PlaylistWizardFieldVisuals(
    fill = if (emphasized) lerp(surface, onSurface, 0.075f) else surface,
    stroke = when {
        invalid -> error
        focused -> key
        emphasized -> onSurface.copy(alpha = 0.26f)
        else -> outline
    },
    label = if (invalid) error else if (emphasized) onSurface
        else onSurface.copy(alpha = 0.72f),
    width = when {
        focused || invalid -> 1.5.dp
        emphasized -> 1.dp
        else -> 0.5.dp
    },
)

@Composable
internal fun PlaylistWizardTextEntry(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    error: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    multiline: Boolean = false,
    emphasized: Boolean = false,
) {
    var fieldFocused by remember { mutableStateOf(false) }
    val appearance = playlistWizardFieldVisuals(
        emphasized = emphasized,
        focused = fieldFocused,
        invalid = error,
        surface = MaterialTheme.colorScheme.surfaceVariant,
        onSurface = MaterialTheme.colorScheme.onSurface,
        outline = MaterialTheme.colorScheme.outlineVariant,
        key = appleMusicKeyColor(),
        error = MaterialTheme.colorScheme.error,
    )
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            label,
            style = if (emphasized) MaterialTheme.typography.labelLarge
                else MaterialTheme.typography.labelMedium,
            color = appearance.label,
        )
        val shape = RoundedCornerShape(12.dp)
        Box(
            modifier = Modifier.fillMaxWidth()
                .onFocusChanged { fieldFocused = it.hasFocus }
                .clip(shape)
                .background(appearance.fill)
                .border(appearance.width, appearance.stroke, shape)
                .testTag("playlist-wizard-field-boundary"),
        ) {
            PillTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = if (multiline) "Adicionar descrição" else "Digite aqui",
                modifier = Modifier.heightIn(min = if (multiline) 96.dp else 48.dp),
                container = appearance.fill,
                keyboardOptions = keyboardOptions,
                accessibilityLabel = label,
                multiline = multiline,
            )
        }
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@Composable
internal fun PlaylistWizardSearchEntry(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(MaterialTheme.colorScheme.onSurface.copy(alpha=.09f))
        .heightIn(min=46.dp).padding(horizontal=14.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Icon(com.music.aria.ui.icons.AriaIcons.Search,contentDescription=null,tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(19.dp))
        Spacer(Modifier.size(9.dp))
        androidx.compose.foundation.text.BasicTextField(
            value=value, onValueChange=onValueChange, singleLine=true,
            textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),
            cursorBrush=androidx.compose.ui.graphics.SolidColor(appleMusicKeyColor()),
            modifier=Modifier.weight(1f).padding(vertical=10.dp)
                .semantics { contentDescription = placeholder }
                .testTag("playlist-wizard-search"),
            decorationBox={ inner ->
                Box {
                    if(value.isEmpty()) Text(placeholder,style=MaterialTheme.typography.bodyLarge,
                        color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                    inner()
                }
            })
        if(value.isNotEmpty()) androidx.compose.material3.IconButton(onClick={onValueChange("")}) {
            Icon(PlaylistEditorIcons.Close, "Limpar busca", modifier=Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun PlaylistWizardSegmentedBrowser(type:CanonicalPlaylistBrowseType, select:(CanonicalPlaylistBrowseType)->Unit) {
    ComposerReferenceSegments(listOf("Músicas","Álbuns","Artistas"),
        CanonicalPlaylistBrowseType.entries.indexOf(type)) { select(CanonicalPlaylistBrowseType.entries[it]) }
}

@Composable
internal fun PlaylistWizardSegmented(
    first: String,
    second: String,
    firstSelected: Boolean,
    onSelectFirst: () -> Unit,
    onSelectSecond: () -> Unit,
) {
    // The local music browser already owns the segmented UI and its behavior.
    ComposerReferenceSegments(listOf(first,second),if(firstSelected)0 else 1) {
        if(it==0)onSelectFirst() else onSelectSecond()
    }
}

/** A playlist type is a real choice with a purpose, not a legacy two-stop
 * slider. These native tiles share the catalog surface, Apple key and
 * checked state used throughout the new Library. */
@Composable
internal fun PlaylistWizardKindCards(
    normalSelected: Boolean,
    onNormal: () -> Unit,
    onSmart: () -> Unit,
    locked: Boolean = false,
) {
    SettingsGroupSurface {
        Row(Modifier.fillMaxWidth().padding(4.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            if(!locked || normalSelected) PlaylistComposerKind(
                "Normal",normalSelected,if(locked)null else onNormal,
                Modifier.weight(1f),"playlist-kind-normal")
            if(!locked || !normalSelected) PlaylistComposerKind(
                "Inteligente",!normalSelected,if(locked)null else onSmart,
                Modifier.weight(1f),"playlist-kind-smart")
        }
    }
}

@Composable
private fun PlaylistWizardKindCard(
    title: String,
    detail: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: (() -> Unit)?,
    tag: String,
    modifier: Modifier = Modifier,
) {
    val key = appleMusicKeyColor()
    val shape = RoundedCornerShape(16.dp)
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier = modifier
            .heightIn(min = 110.dp)
            .clip(shape)
            .background(fill)
            .border(
                width = if (selected) 1.5.dp else 0.75.dp,
                color = if (selected) key
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                shape = shape,
            )
            .then(
                if (onClick == null) Modifier
                else Modifier.clickable(role = Role.RadioButton, onClick = onClick)
            )
            .semantics { this.selected = selected }
            .testTag(tag)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            if (selected) Icon(
                imageVector = PlaylistEditorIcons.Check, contentDescription = null,
                tint = key, modifier = Modifier.size(19.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

/**
 * Source selection expands INSIDE the existing native grouped card.
 *
 * No ModalBottomSheet, second window, screen dim or extra navigation route.
 * A single native surface owns the summary, chevron and selected source rows.
 * Only the choices animate (short vertical reveal and quiet fade); the
 * header, keyboard/focus owners and the rest of the wizard stay mounted.
 */
@Composable
internal fun PlaylistWizardExpandableSourceSelector(
    choice: PlaylistWizardSourceChoice,
    options: List<PlaylistWizardSourceChoice>,
    selectedValue: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onChoose: (String?) -> Unit,
    reduceMotion: Boolean = false,
    compactLabel: Boolean = false,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        ComposerMusicGroup(modifier=Modifier.testTag("playlist-composer-source-group")) {
            ComposerMusicRow(title=if(compactLabel)"Fontes" else "Fontes de origem",value=if(compactLabel && choice.value==null)"Todas" else choice.title,onClick=onToggle,dense=compactLabel,
                modifier=Modifier.testTag("playlist-source-selector").semantics {
                    contentDescription="Fonte selecionada: ${choice.title}"
                    stateDescription=if(expanded)"Expandido" else "Recolhido"
                },trailing={
                    Icon(if(expanded)PlaylistEditorIcons.ChevronUp else PlaylistEditorIcons.ChevronDown,
                        contentDescription=null,tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(16.dp))
                })
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else
                    expandVertically(expandFrom = Alignment.Top, animationSpec = tween(180)) +
                        fadeIn(initialAlpha = 0.88f, animationSpec = tween(145)),
                exit = if (reduceMotion) ExitTransition.None else
                    shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = tween(155)) +
                        fadeOut(animationSpec = tween(110)),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    PlaylistWizardSourceChoices(
                        options = options,
                        selectedValue = selectedValue,
                        onChoose = onChoose,
                    )
                }
            }
        }
    }
}

internal data class PlaylistWizardSourceChoice(
    val value: String?,
    val title: String,
    val caption: String,
    val icon: ImageVector,
)

/** Same editorial checked tiles as playlist-kind selection; preserves source
 * IDs exactly and makes their scope explicit before the user picks one. */
@Composable
internal fun PlaylistWizardSourceChoices(
    options: List<PlaylistWizardSourceChoice>,
    selectedValue: String?,
    onChoose: (String?) -> Unit,
) {
    // Only the wizard LazyColumn owns vertical scrolling. Nesting a second
    // 428dp scroll viewport inside an expanding LazyColumn gives clipped rows
    // semantic click targets whose screen coordinates can overlap the first
    // ("Todas as fontes") row. With one owner, scroll-to and physical taps
    // target the actual Navidrome account, even low down in a long source list.
    // The selection card still expands inline; the surrounding form scrolls.
    Column(
        modifier = Modifier.fillMaxWidth()
            .testTag("playlist-source-choice-list"),
    ) {
        options.forEachIndexed { index, option ->
            val selected = option.value == selectedValue
            val key = appleMusicKeyColor()
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable(role = Role.RadioButton) { onChoose(option.value) }
                    .semantics { this.selected = selected }
                    .testTag(
                        "playlist-source-option-" +
                            (option.value?.replace(Regex("[^A-Za-z0-9-]"), "-") ?: "all"),
                    )
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = option.icon,
                    contentDescription = null,
                    tint = if (selected) key else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = option.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = option.caption,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                    )
                }
                if (selected) Icon(
                    imageVector = PlaylistEditorIcons.Check,
                    contentDescription = null,
                    tint = key,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (index < options.lastIndex) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = 56.dp, end = 18.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/** Actions in rule groups are navigation commands, not large form buttons. */
internal data class PlaylistWizardRuleAction(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
internal fun PlaylistWizardRuleActions(options: List<PlaylistWizardRuleAction>) {
    if (options.isEmpty()) return
    ComposerMusicGroup(modifier=Modifier.testTag("playlist-composer-rule-actions")) {
        options.forEachIndexed { index, option ->
            ComposerMusicRow(
                title = option.label,
                icon = option.icon,
                iconTint = appleMusicKeyColor(),
                accentAction=true,
                enabled = option.enabled,
                onClick = option.onClick,
                reserveIconSpace = false,
                minHeight = 48.dp,
                trailing = {}, // Actions do not navigate into another hierarchy.
            )
            if (index < options.lastIndex) ComposerMusicDivider()
        }
    }
}

internal data class PlaylistWizardNavOption(
    val title: String,
    val description: String = "",
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val onClick: () -> Unit,
)

@Composable
private fun PlaylistWizardNavigationSubtitle(
    description: String,
    maxLines: Int = 1,
) {
    Text(
        description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Field-picker composition follows the search result list: no grouped card,
 * category section headers, filter chips or trailing navigation chevrons.
 * The field itself is the entire touch target. Colours and glyphs remain
 * BitChord's, not the reference mock's blue assets.
 */
@Composable
internal fun PlaylistWizardFieldList(options: List<PlaylistWizardNavOption>) {
    ComposerMusicGroup(modifier=Modifier.testTag("playlist-field-flat-list")) {
        options.forEachIndexed { index, option ->
            if(index>0) ComposerMusicDivider()
            ComposerMusicRow(title=option.title,onClick=option.onClick,modifier=Modifier.testTag("playlist-field-row"))
        }
    }
}

/**
 * The subdivisions are navigation tabs, like Search, never chips/pills or
 * in-list section headers. Keep BitChord's native typography and palette.
 */
@Composable
internal fun PlaylistWizardFieldTabs(
    tabs: List<SmartConditionFieldTab>,
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    if (tabs.isEmpty()) return
    // Use the same real Search tab component rather than a second selector
    // with different underline thickness, tint and label rhythm.
    // The semantic keys continue to own filtering in the condition wizard.
    Box(Modifier.fillMaxWidth().testTag("playlist-field-search-tabs")) {
        AppleSearchOriginTabs(
            options = tabs.map { it.label },
            selectedIndex = tabs.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0),
            onSelect = { index -> tabs.getOrNull(index)?.let { onSelect(it.key) } },
        )
    }
}

/** Native library/settings rows, not independent Material3 action cards. */
@Composable
internal fun PlaylistWizardNavigationList(options: List<PlaylistWizardNavOption>) {
    val categories = options.isNotEmpty() && options.all { it.icon != null }
    SettingsGroupSurface(
        modifier = if (categories) Modifier.testTag("playlist-category-group")
            else Modifier,
    ) {
        options.forEachIndexed { index, option ->
            SettingsRow(
                title = option.title,
                subtitleContent = if (option.description.isNotBlank()) {
                    { PlaylistWizardNavigationSubtitle(option.description) }
                } else null,
                onClick = option.onClick,
                reserveIconSpace = false,
                minHeight = if (categories) 64.dp else 52.dp,
                leading = if (categories) {
                    {
                        Box(
                            modifier = Modifier.size(32.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                .testTag("playlist-category-icon-badge"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = option.icon ?: PlaylistEditorIcons.Music,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                } else null,
                trailing = {}, // Flat condition and category rows have no chevrons.
            )
            if (index < options.lastIndex) RowDivider()
        }
    }
}


/**
 * Compact two-column selection surface for the seven top-level rule families.
 * The final unpaired category spans the available width rather than creating
 * a visually empty right-hand slot. Nested field navigation stays a native list.
 * These proportions are a BitChord adaptation, not measured Apple Music tokens.
 */
@Composable
internal fun PlaylistWizardCategoryGrid(
    options: List<PlaylistWizardNavOption>,
    modifier: Modifier = Modifier,
    distributeRows: Boolean = false,
) {
    if (options.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth().testTag("playlist-category-grid"),
        verticalArrangement = if (distributeRows) Arrangement.SpaceEvenly
            else Arrangement.spacedBy(10.dp),
    ) {
        options.chunked(2).forEach { pair ->
            if (pair.size == 1) {
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .testTag("playlist-category-wide-tile"),
                ) {
                    PlaylistWizardCategoryTile(
                        option = pair.first(),
                        modifier = Modifier.fillMaxWidth(),
                        wide = true,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlaylistWizardCategoryTile(pair[0], Modifier.weight(1f), wide = false)
                    PlaylistWizardCategoryTile(pair[1], Modifier.weight(1f), wide = false)
                }
            }
        }
    }
}

@Composable
private fun PlaylistWizardCategoryTile(
    option: PlaylistWizardNavOption,
    modifier: Modifier,
    wide: Boolean,
) {
    androidx.compose.material3.Surface(
        onClick = option.onClick,
        modifier = modifier.heightIn(min = if (wide) 92.dp else 132.dp)
            .testTag("playlist-category-tile"),
        shape = GroupShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
    ) {
        if (wide) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlaylistWizardCategoryGlyph(option.icon)
                Box(modifier = Modifier.weight(1f)) {
                    PlaylistWizardCategoryLabels(option)
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                PlaylistWizardCategoryGlyph(option.icon)
                PlaylistWizardCategoryLabels(option)
            }
        }
    }
}

@Composable
private fun PlaylistWizardCategoryGlyph(icon: ImageVector?) {
    Box(
        modifier = Modifier.size(32.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .testTag("playlist-category-icon"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon ?: PlaylistEditorIcons.Music,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun PlaylistWizardCategoryLabels(option: PlaylistWizardNavOption) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            option.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (option.description.isNotBlank()) {
            Text(
                option.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun PlaylistWizardSelectionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    // One native SettingsRow used by the wizard AND by the unified Library's
    // playlist destination picker. Keep its artwork slot, insets and selected
    // semantics in one place; do not invent another row composition.
    SettingsRow(
        title = label,
        subtitle = subtitle,
        leading = leading,
        onClick = onClick,
        reserveIconSpace = false,
        modifier = Modifier.testTag("native-playlist-selection-row")
            .semantics { this.selected = selected },
        trailing = {
            if (selected) {
                Icon(
                    PlaylistEditorIcons.Check,
                    contentDescription = "Selecionado",
                    tint = appleSelectionAccentColor(
                        selected = true,
                        neutral = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

/**
 * A deliberately neutral local cover placeholder. The V2 definition has no
 * persisted artwork field, so this is NOT a claimed album/track image or an
 * inert "change cover" button. Artwork editing can become interactive only
 * after the playlist-art persistence contract exists.
 */
@Composable
internal fun PlaylistWizardArtworkPlaceholder(
    dimension: Dp = 224.dp,
) {
    // The normal release/folder placeholder already defines this treatment.
    CoverPlaceholder(
        icon = PlaylistEditorIcons.Music,
        modifier = Modifier.size(dimension).clip(SLEEVE_SHAPE)
            .semantics { contentDescription = "Capa padrão da playlist" },
        iconFraction = 0.39f,
    )
}

@Composable
private fun PlaylistComposerKind(title:String,selected:Boolean,onClick:(()->Unit)?,modifier:Modifier,tag:String) {
    Box(modifier.heightIn(min=42.dp).clip(RoundedCornerShape(10.dp))
        .background(if(selected)MaterialTheme.colorScheme.surface else Color.Transparent)
        .then(if(onClick!=null)Modifier.clickable(role=Role.RadioButton,onClick=onClick) else Modifier)
        .semantics{this.selected=selected}.testTag(tag),contentAlignment=Alignment.Center) {
        Text(title,style=MaterialTheme.typography.bodyMedium,
            color=if(selected)appleMusicKeyColor() else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Category drill-in uses the same grouped navigation as musical settings. */
@Composable
internal fun PlaylistComposerCategoryList(options:List<PlaylistWizardNavOption>) {
    SettingsGroupSurface(modifier=Modifier.testTag("playlist-composer-category-list")) {
        options.forEachIndexed{index,option->
            if(index>0)RowDivider(startInset=16.dp)
            SettingsRow(title=option.title,reserveIconSpace=false,onClick=option.onClick)
        }
    }
}

/** Aria-specific editor content, composed with the native catalog's flat list rhythm. */
@Composable
internal fun ComposerMusicGroup(modifier:Modifier=Modifier,content:@Composable ()->Unit) {
    Column(modifier.fillMaxWidth()) { content() }
}
@Composable
internal fun ComposerMusicDivider(startInset:Dp=0.dp) {
    HorizontalDivider(Modifier.padding(start=startInset),thickness=0.5.dp,color=MaterialTheme.colorScheme.outlineVariant)
}
@Composable
internal fun ComposerMusicRow(
    title:String, subtitle:String?=null, subtitleContent:(@Composable ()->Unit)?=null,
    value:String?=null, reserveIconSpace:Boolean=false, icon:ImageVector?=null,
    iconTint:Color=MaterialTheme.colorScheme.onSurfaceVariant, enabled:Boolean=true,
    onClick:(()->Unit)?=null,trailing:(@Composable ()->Unit)?=null,
    minHeight:Dp=48.dp,modifier:Modifier=Modifier,accentAction:Boolean=false,iconTile:Boolean=false,
    dense:Boolean=false,
    valueColor:Color=MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val foreground=if(accentAction)appleMusicKeyColor() else MaterialTheme.colorScheme.onBackground
    Row(modifier.fillMaxWidth()
        .then(if(onClick!=null)Modifier.clickable(enabled=enabled,onClick=onClick) else Modifier)
        .heightIn(min=minHeight).padding(vertical=if(dense)3.dp else 5.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        if(icon!=null) {
            if(iconTile) Box(Modifier.size(43.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha=.10f)),contentAlignment=Alignment.Center) {
                Icon(icon,contentDescription=null,tint=MaterialTheme.colorScheme.onSurface,modifier=Modifier.size(24.dp))
            } else Icon(icon,contentDescription=null,tint=iconTint.copy(alpha=iconTint.alpha*(if(dense).83f else 1f)),modifier=Modifier.size(if(dense)19.dp else 21.dp))
        }
        else if(reserveIconSpace) Spacer(Modifier.size(if(dense)19.dp else 21.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(if(dense)1.dp else 2.dp)) {
            Text(title,color=foreground.copy(alpha=if(enabled)1f else .45f),
                style=MaterialTheme.typography.bodyLarge.copy(fontSize=17.sp,fontWeight=androidx.compose.ui.text.font.FontWeight(400)),maxLines=2,overflow=TextOverflow.Ellipsis)
            if(subtitleContent!=null)subtitleContent() else if(!subtitle.isNullOrBlank())Text(subtitle,
                color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(value!=null)Text(value,modifier=Modifier.weight(.75f,fill=true),
            style=MaterialTheme.typography.bodyMedium,color=valueColor,
            textAlign=TextAlign.End,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(trailing!=null)trailing()
        else if(onClick!=null)Icon(PlaylistEditorIcons.ChevronDown,contentDescription=null,
            tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(14.dp).then(
                if(value==null) Modifier.graphicsLayer { rotationZ=-90f } else Modifier))
    }
}

@Composable
internal fun ComposerSectionHeader(title:String,detail:String?=null,onClick:(()->Unit)?=null,modifier:Modifier=Modifier) {
    Row(modifier.fillMaxWidth().then(if(onClick!=null)Modifier.clickable(onClick=onClick) else Modifier)
        .heightIn(min=38.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(title,style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onBackground,modifier=Modifier.weight(1f))
        if(detail!=null)Text(detail,style=MaterialTheme.typography.bodyMedium,color=appleMusicKeyColor())
        if(onClick!=null)Icon(PlaylistEditorIcons.ChevronDown,null,tint=MaterialTheme.colorScheme.onSurfaceVariant,
            modifier=Modifier.size(16.dp).graphicsLayer{rotationZ=-90f})
    }
}

@Composable
internal fun ComposerPickerTabs(options:List<String>,selectedIndex:Int,onSelect:(Int)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        options.forEachIndexed { index,label ->
            val selected=index==selectedIndex
            Column(Modifier.weight(1f).clickable(role=Role.Tab){onSelect(index)}
                .semantics{this.selected=selected},horizontalAlignment=Alignment.CenterHorizontally) {
                Box(Modifier.height(42.dp),contentAlignment=Alignment.Center) {
                    Text(label,style=MaterialTheme.typography.bodyMedium,
                        color=if(selected)appleMusicKeyColor() else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box(Modifier.fillMaxWidth().height(2.dp).background(
                    if(selected)appleMusicKeyColor() else MaterialTheme.colorScheme.outlineVariant))
            }
        }
    }
}

@Composable
internal fun ComposerReferenceSegments(options:List<String>, selectedIndex:Int, choose:(Int)->Unit) {
    val dark=MaterialTheme.colorScheme.background.luminance()<.5f
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
        .background(if(dark)Color(0xFF323136) else Color(0xFFEEEEF0)).padding(3.dp),
        horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        options.forEachIndexed { i,label ->
            val active=i==selectedIndex
            Box(Modifier.weight(1f).heightIn(min=36.dp).clip(RoundedCornerShape(8.dp))
                .background(if(active)if(dark)Color(0xFF606065) else Color.White else Color.Transparent)
                .clickable{choose(i)}.semantics{selected=active},contentAlignment=Alignment.Center) {
                Text(label,style=MaterialTheme.typography.bodyMedium,
                    color=if(dark)Color.White else Color(0xFF151516))
            }
        }
    }
}
