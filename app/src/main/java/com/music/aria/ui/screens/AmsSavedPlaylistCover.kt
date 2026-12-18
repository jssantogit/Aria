package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebArtworkUrl
import com.music.aria.data.listening.SavedSmartPlaylistV2Definition
import com.music.aria.data.listening.selectsOnlineCatalog
import com.music.aria.playback.AmsPreviewRoute
import kotlinx.coroutines.flow.MutableStateFlow

/** Only artwork from evaluated members; this is not a playlist or playback cache. */
internal object AmsSavedPlaylistCover {
    internal data class Snapshot(
        val definition: SavedSmartPlaylistV2Definition,
        val rows: List<V2DisplayRow>,
    )

    private const val MAX_SNAPSHOTS = 32
    val snapshots = MutableStateFlow<Map<String, Snapshot>>(emptyMap())

    @Synchronized
    fun remember(definition: SavedSmartPlaylistV2Definition, rows: List<V2DisplayRow>) {
        if (!definition.query.rules.selectsOnlineCatalog() || !definition.coverUri.isNullOrBlank()) return
        val covers = amsSavedPlaylistCoverRows(rows)
        val updated = LinkedHashMap(snapshots.value)
        updated.remove(definition.id)
        if (covers.isNotEmpty()) updated[definition.id] = Snapshot(definition, covers)
        if (updated.size > MAX_SNAPSHOTS) updated.remove(updated.keys.first())
        snapshots.value = updated
    }
}

internal fun amsSavedPlaylistCoverRows(rows: List<V2DisplayRow>): List<V2DisplayRow> =
    rows.asSequence().mapNotNull { row ->
        if (AmsPreviewRoute.fromScopedId(row.id) == null) return@mapNotNull null
        val artwork = appleMusicWebArtworkUrl(row.localArtworkUri) ?: return@mapNotNull null
        V2DisplayRow(id = row.id, title = row.title, artist = row.artist, localArtworkUri = artwork)
    }.distinctBy { it.localArtworkUri }.take(4).toList()

@Composable
internal fun AmsSavedPlaylistCoverArt(definition: SavedSmartPlaylistV2Definition, modifier: Modifier) {
    val snapshots by AmsSavedPlaylistCover.snapshots.collectAsStateWithLifecycle()
    val rows = snapshots[definition.id]?.takeIf { it.definition.query == definition.query }?.rows.orEmpty()
    CanonicalPlaylistCoverArt(rows, modifier, customCoverUri = definition.coverUri)
}
