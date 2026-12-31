package com.music.aria.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.music.aria.data.listening.CanonicalStaticPlaylistRepository
import com.music.aria.data.listening.SavedCanonicalStaticPlaylist
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import kotlinx.coroutines.flow.collectLatest

/** One repository and observation adapter for every normal-playlist destination. */
@Composable
internal fun rememberCanonicalPlaylistRepository(context: Context): CanonicalStaticPlaylistRepository =
    remember(context.applicationContext) {
        CanonicalStaticPlaylistRepository(
            SmartPlaylistDefinitionDatabase.get(context.applicationContext).staticPlaylistDao(),
        )
    }

@Composable
internal fun rememberCanonicalSavedPlaylists(
    repository: CanonicalStaticPlaylistRepository,
): State<List<SavedCanonicalStaticPlaylist>?> = produceState(initialValue = null, key1 = repository) {
    repository.observe().collectLatest { value = it }
}
