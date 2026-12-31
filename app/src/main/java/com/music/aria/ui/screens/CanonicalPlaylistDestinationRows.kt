package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.music.aria.data.listening.SavedCanonicalStaticPlaylist

internal fun filterCanonicalPlaylistDestinations(
    playlists: List<SavedCanonicalStaticPlaylist>,
    search: String,
): List<SavedCanonicalStaticPlaylist> =
    playlists.filter { it.name.contains(search.trim(), ignoreCase = true) }

internal fun canonicalPlaylistDestinationAvailable(
    playlists: List<SavedCanonicalStaticPlaylist>?,
    selectedId: String?,
): Boolean = selectedId != null && playlists?.any { it.id == selectedId } == true

/** One normal-playlist destination surface. Hosts own source proof and persistence. */
@Composable
internal fun CanonicalPlaylistDestinationRows(
    playlists: List<SavedCanonicalStaticPlaylist>?,
    search: String,
    onSearch: (String) -> Unit,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    busy: Boolean,
    preparing: Boolean = false,
) {
    PlaylistWizardSearchEntry(
        value = search,
        onValueChange = { if (!busy) onSearch(it) },
        placeholder = "Buscar playlist",
    )
    SettingsRow(
        icon = Icons.Rounded.Add,
        title = "Nova playlist",
        subtitle = "Criar uma playlist normal",
        reserveIconSpace = false,
        onClick = { if (!busy) onCreate() },
        trailing = {
            if (preparing) CircularProgressIndicator(modifier = Modifier.size(20.dp))
        },
    )
    RowDivider()
    if (playlists == null) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 70.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
        }
    } else {
        val filtered = filterCanonicalPlaylistDestinations(playlists, search)
        if (filtered.isEmpty()) {
            Text(
                "Nenhuma playlist normal encontrada.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(filtered, key = { it.id }) { saved ->
                    PlaylistWizardSelectionRow(
                        label = saved.name,
                        subtitle = "${saved.recordingIds.size} faixas",
                        selected = selectedId == saved.id,
                        onClick = { if (!busy) onSelect(saved.id) },
                        leading = {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp))) {
                                CanonicalStaticPlaylistCoverArt(
                                    playlist = saved,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        },
                    )
                    RowDivider()
                }
            }
        }
    }
}
