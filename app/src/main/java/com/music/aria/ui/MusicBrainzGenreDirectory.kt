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
    fun purgeRevoked() {
        if (owner !== gate() || lease?.isCurrent() != true) {
            job?.cancel()
            job = null
            lease = null
            owner = null
            loadedAt = 0L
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
        val task = scope.launch(Dispatchers.IO,start=CoroutineStart.LAZY) {
            val rows = mutableListOf<NativeGenreObservation>()
            var offset = 0
            for (index in 1..20) {
                val read = search.genreDirectoryPage(offset) as? MusicBrainzCatalogSearchResult.Success ?: break
                if (lease !== access || !access.isCurrent() || gate() !== current) return@launch
                rows += read.page.items
                _genres.value = dynamicNativeGenres(rows,setOf(BuiltInProviderKeys.MUSICBRAINZ))
                val next = read.page.nextOffset ?: break
                if (next <= offset) break
                offset = next
            }
            if (lease === access && access.isCurrent() && gate() === current && rows.isNotEmpty())
                loadedAt = System.currentTimeMillis()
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
