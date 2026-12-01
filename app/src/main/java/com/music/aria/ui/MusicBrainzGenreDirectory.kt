package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bounded, revocable, progressively published directory with a single reader. */
internal class MusicBrainzGenreDirectory(
    private val scope: CoroutineScope,
    private val gate: () -> ProviderPolicyGate?,
    private val search: MusicBrainzCatalogSearch,
) {
    private val _genres = MutableStateFlow<List<NativeGenreObservation>>(emptyList())
    val genres = _genres.asStateFlow()
    private var job: Job? = null
    private var lease: ProviderReadLease? = null
    private var owner: ProviderPolicyGate? = null
    private var loadedAt = 0L
    private var checkpoint = MusicBrainzGenreCheckpoint()
    fun purgeRevoked() {
        if (owner !== gate() || lease?.isCurrent() != true) {
            job?.cancel()
            job = null
            lease = null
            owner = null
            loadedAt = 0L
            checkpoint = MusicBrainzGenreCheckpoint()
            _genres.value = emptyList()
        }
    }
    fun load() {
        purgeRevoked()
        if (job?.isActive == true || (loadedAt != 0L &&
                System.currentTimeMillis()-loadedAt in 0L until 15L*60L*1000L)) return
        val current = gate() ?: return
        val access = ProviderReadLease.acquire(current,listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ)) ?: return
        owner = current
        lease = access
        val task = scope.launch(start=CoroutineStart.LAZY) {
            if (checkpoint.complete) checkpoint = MusicBrainzGenreCheckpoint()
            for (index in 1..20) {
                val offset = checkpoint.nextOffset ?: break
                val read = withContext(Dispatchers.IO) { search.genreDirectoryPage(offset) }
                    as? MusicBrainzCatalogSearchResult.Success ?: break
                if (lease !== access || !access.isCurrent() || gate() !== current) return@launch
                val updated = checkpoint.accept(read.page)
                if (updated == null) {
                    // Directory changed during traversal: restart on next visit.
                    // Keep the published snapshot until a fresh page succeeds.
                    checkpoint = MusicBrainzGenreCheckpoint()
                    break
                }
                checkpoint = updated
                _genres.value = dynamicNativeGenres(updated.rows,setOf(BuiltInProviderKeys.MUSICBRAINZ))
                if (updated.complete) {
                    loadedAt = System.currentTimeMillis()
                    break
                }
            }
        }
        job = task
        val unregister = access.cancelJobOnRevoke(task)
        task.invokeOnCompletion { unregister() }
        task.start()
    }
    fun category(tag: String): NativeGenreObservation? {
        purgeRevoked()
        val id = musicBrainzNativeGenreId(tag) ?: return null
        return _genres.value.singleOrNull { it.key.nativeId == id }
    }
}

internal fun observedMusicBrainzExploreGenres(
    ordered: List<ProviderKey>, rows: List<NativeGenreObservation>,
): List<CanonicalExploreGenre> = dynamicNativeGenres(rows,ordered.toSet())
    .filter { it.key.provider == BuiltInProviderKeys.MUSICBRAINZ }
    .filterNot { row -> canonicalAllExploreGenres.any {
        nativeGenreLabelKey(it.tag) == row.title.lowercase(java.util.Locale.ROOT) ||
            nativeGenreLabelKey(it.title) == row.title.lowercase(java.util.Locale.ROOT)
    } }
    .map { CanonicalExploreGenre(musicBrainzNativeGenreTag(it),it.title) }
