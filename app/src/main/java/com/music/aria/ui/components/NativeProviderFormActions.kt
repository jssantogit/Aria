package com.music.aria.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.music.aria.ui.theme.appleMusicKeyColor

/** Settings-style action row: no stacked promotional buttons in a credential form. */
@Composable
internal fun NativeProviderFormPrimaryAction(
    label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
    loading:Boolean=false,tag:String="native-settings-primary-action",
    loadingTag:String="native-settings-primary-action-loading",
) {
    Row(modifier.fillMaxWidth().heightIn(min=48.dp)
        .clickable(enabled=enabled&&!loading,role=Role.Button,onClick=onClick).testTag(tag),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,style=MaterialTheme.typography.bodyLarge,
            color=if(enabled)appleMusicKeyColor() else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.5f),
            modifier=Modifier.weight(1f))
        if(loading) CircularProgressIndicator(Modifier.size(20.dp).testTag(loadingTag),
            color=MaterialTheme.colorScheme.onSurfaceVariant,strokeWidth=2.dp)
    }
}

@Composable
internal fun NativeProviderFormSecondaryAction(
    label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,
) {
    val destructive=label.startsWith("Desconectar",true)||label.startsWith("Esquecer",true)
    androidx.compose.material3.HorizontalDivider(thickness=.5.dp,color=MaterialTheme.colorScheme.outline)
    Row(modifier.fillMaxWidth().heightIn(min=48.dp)
        .clickable(enabled=enabled,role=Role.Button,onClick=onClick).testTag("native-settings-secondary-action"),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,style=MaterialTheme.typography.bodyLarge,
            color=if(!enabled)MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.5f)
                else if(destructive)MaterialTheme.colorScheme.error else appleMusicKeyColor())
    }
}
