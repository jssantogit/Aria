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
                val prior = checkpoint
                val updated = withContext(Dispatchers.Default) { prior.accept(read.page) }
                if (lease !== access || !access.isCurrent() || gate() !== current) return@launch
                if (updated == null) {
                    // Directory changed during traversal: restart on next visit.
                    // Keep the published snapshot until a fresh page succeeds.
                    checkpoint = MusicBrainzGenreCheckpoint()
                    break
                }
                val admitted = withContext(Dispatchers.Default) {
                    dynamicNativeGenres(updated.rows, setOf(BuiltInProviderKeys.MUSICBRAINZ))
                }
                if (lease !== access || !access.isCurrent() || gate() !== current) return@launch
                checkpoint = updated
                _genres.value = admitted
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

/**
 * MusicBrainz genre/all is a flat vocabulary, not an authoritative root/child
 * classification. Keep provider routes and use explicit editorial navigation
 * edges only, without claiming equivalent search predicates. Unknown entries
 * are searchable, not promoted to the main Explore grid.
 */
private val mbAdditionalRootLabels = setOf(
    "blues", "country", "reggae", "soul", "funk", "gospel", "latin", "world music",
    "disco", "ska", "flamenco", "samba", "bossa nova", "forró", "sertanejo",
)
private val mbEditorialStyleParents = mapOf(
    "country blues" to "country", "country boogie" to "country",
    "country folk" to "country", "country gospel" to "country",
    "country pop" to "country", "country rap" to "country",
    "country rock" to "country", "country soul" to "country",
    "country yodeling" to "country", "countrypolitan" to "country",
    "acoustic blues" to "blues", "chicago blues" to "blues",
    "delta blues" to "blues", "electric blues" to "blues",
    "blues rock" to "blues", "soul jazz" to "jazz", "free jazz" to "jazz",
)
internal fun observedMusicBrainzExploreGenres(
    ordered: List<ProviderKey>, rows: List<NativeGenreObservation>,
): List<CanonicalExploreGenre> {
    val admitted = dynamicNativeGenres(rows, ordered.toSet())
        .filter { it.key.provider == BuiltInProviderKeys.MUSICBRAINZ }
    val known = canonicalAllExploreGenres.flatMap {
        listOfNotNull(nativeGenreLabelKey(it.tag), nativeGenreLabelKey(it.title),
            canonicalMusicBrainzGenreLabel(it.tag)?.let(::nativeGenreLabelKey))
    }.toSet()
    val roots = canonicalExploreGenres.associate { it.tag to it.tag }.toMutableMap()
    admitted.groupBy { nativeGenreLabelKey(it.title) }.forEach { (label, matches) ->
        if (label != null && label in mbAdditionalRootLabels && matches.size == 1)
            roots[label] = musicBrainzNativeGenreTag(matches.single())
    }
    return admitted.mapNotNull { row ->
        val label = nativeGenreLabelKey(row.title) ?: return@mapNotNull null
        if (label in known) return@mapNotNull null
        val parent = mbEditorialStyleParents[label]?.let(roots::get)
        CanonicalExploreGenre(
            musicBrainzNativeGenreTag(row), row.title, parent,
            rootEligible = label in mbAdditionalRootLabels && roots[label] == musicBrainzNativeGenreTag(row),
        )
    }
}
