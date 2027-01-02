package com.music.aria.ui.screens
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.music.aria.ui.icons.PlaylistEditorIcons
import com.music.aria.ui.theme.appleMusicKeyColor

/**
 * One multi-selection control for rows and cards in the remote Library.
 * Explicit 40dp geometry and selection semantics are BitChord adaptations;
 * no unverified Apple Music dimensions are attributed to these controls.
 */
@Composable
internal fun NativeLibrarySelectionAction(
    selected: Boolean,
    label: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tag: String = "native-library-selection-action",
    minimal:Boolean=false,
) {
    val neutral = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if(minimal)androidx.compose.ui.graphics.Color.Transparent else neutral.copy(alpha = 0.065f))
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        if(minimal && selected) Box(Modifier.size(22.dp).clip(CircleShape).background(appleMusicKeyColor()),contentAlignment=Alignment.Center) {
            Icon(PlaylistEditorIcons.Check,contentDescription=label,tint=com.music.aria.ui.theme.ariaOnAccentColor(),modifier=Modifier.size(14.dp))
    } else if(minimal) Box(Modifier.size(19.dp).then(Modifier.border(1.6.dp,neutral,CircleShape)),
        contentAlignment=Alignment.Center) {
        Icon(PlaylistEditorIcons.Add,contentDescription=label,tint=neutral,modifier=Modifier.size(13.dp))
    } else Icon(
            imageVector = if (selected) PlaylistEditorIcons.Selected
                else PlaylistEditorIcons.Unselected,
            contentDescription = label,
            tint = (if (selected) appleMusicKeyColor() else neutral)
                .copy(alpha = if (enabled) 1f else 0.42f),
            modifier = Modifier.size(if(minimal)22.dp else 23.dp),
        )
    }
}
