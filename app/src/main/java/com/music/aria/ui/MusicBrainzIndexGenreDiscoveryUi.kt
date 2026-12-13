package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** The mounted canonical genre owns the read; no background scan of the library. */
@Composable
internal fun rememberMusicBrainzInstalledIndexResolution(
    viewModel: MainViewModel, tag: String?, amsSupplement: Boolean = false,
): MusicBrainzShardResolution? {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val editorial by viewModel.canonicalGenreResults.collectAsStateWithLifecycle()
    val generation = if (amsSupplement || editorial is UiState.Success)
        viewModel.musicBrainzIndexEditorialGeneration(tag, amsSupplement) else null
    // Appending a page or changing artwork must not restart the signed-index read.
    var resolution by remember(viewModel, tag, policy, generation, amsSupplement) {
        mutableStateOf<MusicBrainzShardResolution?>(null)
    }
    DisposableEffect(viewModel, tag, amsSupplement) {
        viewModel.setMusicBrainzIndexVisibleRoute(tag)
        onDispose { if (tag != null) viewModel.clearMusicBrainzIndexVisibleRoute(tag) }
    }
    LaunchedEffect(viewModel, tag, policy, generation, amsSupplement) {
        resolution = null
        if (tag == null || generation == null ||
            !MusicBrainzIndexAndroidRuntime.configured) return@LaunchedEffect
        val owner = ProviderRuntime.gateOrNull() ?: return@LaunchedEffect
        val lease = acquireMusicBrainzIndexGenreDiscoveryLease(owner) ?: return@LaunchedEffect
        while (lease.isCurrent() && ProviderRuntime.gateOrNull() === owner) {
            val current = try {
                withContext(Dispatchers.IO) {
                    viewModel.refreshMusicBrainzIndexGenreDiscovery(tag, amsSupplement) { partial ->
                        withContext(Dispatchers.Main.immediate) {
                            if (lease.isCurrent() && ProviderRuntime.gateOrNull() === owner &&
                                viewModel.musicBrainzIndexEditorialGeneration(tag, amsSupplement) == generation) {
                                resolution = partial
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            coroutineContext.ensureActive()
            resolution = current?.takeIf {
                lease.isCurrent() && ProviderRuntime.gateOrNull() === owner &&
                    viewModel.musicBrainzIndexEditorialGeneration(tag, amsSupplement) == generation
            }
            delay(if (resolution == null) 60_000L else 15_000L)
        }
        resolution = null
    }
    return resolution
}
