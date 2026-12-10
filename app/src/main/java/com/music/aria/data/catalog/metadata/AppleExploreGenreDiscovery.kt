package com.music.aria.data.catalog.metadata

import java.text.Normalizer
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.CancellationException

/**
 * MusicBrainz tag browse yields search hints, but cannot assign a category to
 * an Apple product by name. The Apple album's primaryGenreName is the only
 * currently available storefront genre signal used by Explore.
 *
 * Conservative exact names avoid treating mainstream Pop as K-pop or broad
 * Alternative/Rock as evidence of a Metal/Punk edition.
 */
internal object AppleExploreGenrePolicy {
    private val known = mapOf(
        "pop" to setOf("pop"),
        "rock" to setOf("rock"),
        "hip-hop" to setOf("hip-hop/rap", "hip hop/rap", "hip-hop", "hip hop"),
        "electronic" to setOf("electronic", "electronica", "eletronica"),
        "k-pop" to setOf("k-pop", "kpop"),
        "rnb" to setOf("r&b/soul", "r&b", "rnb"),
        "jazz" to setOf("jazz"),
        "metal" to setOf("metal"),
        "classical" to setOf("classical", "classica"),
        "folk" to setOf("folk"),
        "ambient" to setOf("ambient"),
        "punk" to setOf("punk"),
        // Exact storefront genre names from Apple's genre taxonomy.
        // A search term alone, a parent genre or title text is not proof.
        "hard rock" to setOf("hard rock"),
        "house" to setOf("house"),
        "techno" to setOf("techno"),
        "trance" to setOf("trance"),
        "smooth jazz" to setOf("smooth jazz"),
        "bluegrass" to setOf("bluegrass"),
        // Curated navigation styles may be queried as exact hypotheses.
        // Their inclusion here does NOT claim Apple publishes that label.
        // Only a matching primaryGenreName from the product can admit it.
        "indie pop" to setOf("indie pop"),
        "alternative rock" to setOf("alternative rock", "rock alternativo"),
        "trap" to setOf("trap"),
        "neo soul" to setOf("neo soul", "neo-soul"),
        "jazz fusion" to setOf("jazz fusion"),
        "death metal" to setOf("death metal"),
        "black metal" to setOf("black metal"),
        "baroque" to setOf("baroque", "barroco"),
        "indie folk" to setOf("indie folk"),
        "dark ambient" to setOf("dark ambient"),
        "post-punk" to setOf("post-punk", "post punk"),
    )
    private val accents = Regex("""\p{M}+""")
    private val whitespace = Regex("""\s+""")
    private fun normalized(raw: String): String =
        Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
            .replace(accents, "")
            .lowercase(Locale.ROOT).replace(whitespace, " ")

    fun supports(tag: String): Boolean = tag in known || itunesNativeGenreLabel(tag) != null

    /** Search term is only a discovery hint; the Apple genre claim is verified below. */
    fun nativeSearchTerm(tag: String): String? = if (!supports(tag)) null else when (tag) {
        "rnb" -> "R&B"
        "hip-hop" -> "Hip-Hop"
        "k-pop" -> "K-Pop"
        else -> tag
    }

    fun matches(tag: String, applePrimaryGenre: String?): Boolean {
        itunesNativeGenreLabel(tag)?.let { return nativeGenreLabelKey(applePrimaryGenre) == it }
        val allowed = known[tag] ?: return false
        if (applePrimaryGenre.isNullOrBlank()) return false
        return normalized(applePrimaryGenre) in allowed
    }
}

internal fun interface AppleNativeGenreSearchSource {
    suspend fun search(term: String, storefront: String): AppleEditorialLoad

    // Optional exact artist lookup; never query another provider.
    suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad? = null
}

internal class ItunesNativeGenreSearchSource(
    private val repository: AppleEditorialCatalogRepository = AppleEditorialCatalogRepository(),
) : AppleNativeGenreSearchSource {
    override suspend fun search(term: String, storefront: String): AppleEditorialLoad =
        repository.searchAlbums(
            query = term, storefront = storefront, limit = 200,
            capability = ProviderCapability.EDITORIAL_DISCOGRAPHY,
            attribute = ItunesCatalogSearchAttribute.GENRE_INDEX,
        )

    override suspend fun artistAlbums(artistId: Long, storefront: String): AppleEditorialLoad =
        repository.artistDiscography(artistId, storefront, limit = 200)
}

/** Only the actual source date can qualify a storefront product as recent. */
internal fun appleGenreEditorialRecentDate(row: ItunesEditorialRelease, today: LocalDate): LocalDate? =
    row.releaseDate?.take(10)?.let { raw ->
        runCatching { LocalDate.parse(raw) }.getOrNull()
    }?.takeIf { it >= today.minusDays(180) && it <= today }

/** Future/malformed dates cannot occupy the bounded editorial pool. Unknown
 * dates remain eligible for discovery, but never count toward recent releases. */
private fun appleGenreEditorialDateAdmitted(row: ItunesEditorialRelease, today: LocalDate): Boolean =
    row.releaseDate?.let { raw ->
        runCatching { LocalDate.parse(raw.take(10)) }.getOrNull()?.let { it <= today } == true
    } ?: true

internal class AppleExploreGenreDiscovery(
    private val catalog: AppleHomeEditorialDiscovery = AppleHomeEditorialDiscovery(),
    private val nativeSource: AppleNativeGenreSearchSource = ItunesNativeGenreSearchSource(),
    private val today: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
) {
    /** Independent Apple search. No MusicBrainz call, seed, MBID or title crosswalk. */
    suspend fun discoverNative(
        tag: String,
        storefront: String = "br",
        expandSparseCapacity: Boolean = false,
        observedCategory: NativeGenreObservation? = null,
        onProgress: suspend (List<ItunesEditorialRelease>) -> Unit = {},
    ): AppleEditorialLoad {
        if (itunesNativeGenreLabel(tag) != null) {
            val category = observedCategory?.takeIf { itunesNativeGenreTag(it) == tag }
                ?: return AppleEditorialLoad.Failure(ItunesCatalogFailure.INVALID_QUERY)
            return discoverNativeObserved(category, storefront, expandSparseCapacity, onProgress)
        }
        val term = AppleExploreGenrePolicy.nativeSearchTerm(tag)
            ?: return AppleEditorialLoad.Failure(ItunesCatalogFailure.INVALID_QUERY)
        return discoverNativeMatching(term, storefront, expandSparseCapacity, onProgress) {
            AppleExploreGenrePolicy.matches(tag, it)
        }
    }

    /** Caller supplies a category from the current admitted taxonomy snapshot.
     * Every result must still independently match the native genre label. */
    suspend fun discoverNativeObserved(
        category: NativeGenreObservation,
        storefront: String = "br",
        expandSparseCapacity: Boolean = false,
        onProgress: suspend (List<ItunesEditorialRelease>) -> Unit = {},
    ): AppleEditorialLoad {
        val label = nativeGenreLabelKey(category.title)
        if (category.key.provider != com.music.aria.data.providers.BuiltInProviderKeys.ITUNES ||
            category.key.storefront != storefront || label == null ||
            category.key.nativeId != label || category.key.kind != NativeGenreKind.UNSPECIFIED ||
            category.evidence != NativeGenreEvidence.VERIFIED_METADATA
        ) return AppleEditorialLoad.Failure(ItunesCatalogFailure.INVALID_QUERY)
        return discoverNativeMatching(category.title.trim(), storefront, expandSparseCapacity, onProgress) {
            nativeGenreLabelKey(it) == label
        }
    }

    private suspend fun discoverNativeMatching(
        term: String,
        storefront: String,
        expandSparseCapacity: Boolean,
        onProgress: suspend (List<ItunesEditorialRelease>) -> Unit,
        matches: (String?) -> Boolean,
    ): AppleEditorialLoad {
        if (!Regex("^[a-z]{2}$").matches(storefront)) {
            return AppleEditorialLoad.Failure(ItunesCatalogFailure.INVALID_QUERY)
        }
        val date = today()
        return when (val found = nativeSource.search(term, storefront)) {
            is AppleEditorialLoad.Failure -> found
            is AppleEditorialLoad.Success -> {
                val grouped = found.releases.asSequence().filter { row ->
                    row.storefront == storefront &&
                        row.appleCollectionId > 0L &&
                        row.artistId?.let { it > 0L } == true &&
                        row.appleScopedId ==
                            "itunes:$storefront:album:${row.appleCollectionId}" &&
                        row.title.isNotBlank() && row.artistName.isNotBlank()
                }.map { row ->
                    row.copy(
                        musicBrainzReleaseGroupId = null, musicBrainzReleaseId = null,
                        musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
                    )
                }.groupBy { it.appleScopedId }
                val initialDisputed = grouped.filterValues { rows -> rows.any { it != rows.first() } }.keys
                val matching = grouped.filterKeys { it !in initialDisputed }.values.map { it.first() }
                    .filter { matches(it.genre) && appleGenreEditorialDateAdmitted(it, date) }
                // iTunes Search has no offset cursor. Keep the complete
                // verified 200-response pool instead of discarding every
                // valid album beyond position 24 before the native pager
                // has an opportunity to reveal it. The UI stays bounded.
                onProgress(matching)
                // A complete response is not proof of exhaustive genre coverage.
                // Only on
                // a dedicated genre screen, use up to three exact Apple
                // artist IDs already evidenced in that genre. Home stays at one
                // request per genre. Every additional album must independently
                // satisfy the same storefront, ID and primaryGenreName checks.
                if (expandSparseCapacity &&
                    found.state in setOf(AppleEditorialReadState.COMPLETE,
                        AppleEditorialReadState.POSSIBLY_TRUNCATED) &&
                    matching.isNotEmpty() && (matching.size < 30 ||
                        matching.count { appleGenreEditorialRecentDate(it, date) != null } < 4)
                ) return expandNativePool(
                    storefront, matching, found.state, onProgress, matches, date, initialDisputed,
                )
                AppleEditorialLoad.Success(
                    matching,
                    when {
                        initialDisputed.isNotEmpty() || found.state == AppleEditorialReadState.POSSIBLY_TRUNCATED ->
                            AppleEditorialReadState.POSSIBLY_TRUNCATED
                        matching.isEmpty() -> AppleEditorialReadState.NOT_IN_STOREFRONT
                        else -> found.state
                    },
                    // Even a zero-match native lookup must report an observed
                    // result rather than disappear from the physical trace.
                    AppleEditorialProbeReport(
                        eligibleSeeds = 1, probesMade = 1, matchingProducts = matching.size,
                        withoutMatchingProducts = if (matching.isEmpty()) 1 else 0,
                        failedRequests = 0,
                        incompleteResponses = if (found.state == AppleEditorialReadState.POSSIBLY_TRUNCATED ||
                            initialDisputed.isNotEmpty()) 1 else 0,
                        budgetLimited = false, conflictingProducts = initialDisputed.size,
                    ),
                )
            }
        }
    }

    private suspend fun expandNativePool(
        storefront: String,
        initial: List<ItunesEditorialRelease>,
        initialState: AppleEditorialReadState,
        onProgress: suspend (List<ItunesEditorialRelease>) -> Unit,
        matches: (String?) -> Boolean,
        date: LocalDate,
        initialDisputed: Set<String>,
    ): AppleEditorialLoad.Success {
        fun recent(row: ItunesEditorialRelease) = appleGenreEditorialRecentDate(row, date) != null
        val initialRecent = initial.count(::recent)
        // Only a sparse recent rail changes nomination order. Stable ties
        // retain source order; no new artist identity or popularity inferred.
        val anchors = (if (initialRecent < 4) initial.sortedByDescending { row ->
            row.releaseDate?.take(10)?.let {
                runCatching { LocalDate.parse(it) }.getOrNull()
            }?.takeIf { it <= date }
        } else initial).mapNotNull { it.artistId }.distinct()
        val pool = initial.associateByTo(linkedMapOf()) { it.appleScopedId }
        val historicalCap = maxOf(30, initial.size)
        val totalCap = historicalCap + (4 - initialRecent).coerceAtLeast(0)
        fun recentDeficit() = (4 - pool.values.count(::recent)).coerceAtLeast(0)
        val disputed = initialDisputed.toMutableSet()
        var probes = 1
        var empty = 0
        var failures = 0
        var incomplete = if (initialState == AppleEditorialReadState.POSSIBLY_TRUNCATED) 1 else 0
        for (artistId in anchors.take(3)) {
            if (pool.size >= historicalCap && recentDeficit() == 0) break
            val response = try {
                nativeSource.artistAlbums(artistId, storefront)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppleEditorialLoad.Failure(ItunesCatalogFailure.UNAVAILABLE)
            } ?: break
            probes++
            if (response !is AppleEditorialLoad.Success) {
                failures++
                break
            }
            if (response.state == AppleEditorialReadState.POSSIBLY_TRUNCATED) incomplete++
            val before = pool.keys.toList()
            val rows = response.releases.filter {
                it.artistId == artistId && it.storefront == storefront &&
                    it.appleCollectionId > 0L &&
                    it.appleScopedId == "itunes:$storefront:album:${it.appleCollectionId}" &&
                    it.title.isNotBlank() && it.artistName.isNotBlank()
            }.map {
                it.copy(
                    musicBrainzReleaseGroupId = null, musicBrainzReleaseId = null,
                    musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
                )
            }.groupBy { it.appleScopedId }
            var added = 0
            // For a deficient release rail, spend existing per-artist
            // capacity on verified recent products before historical ones.
            val nominations = if (recentDeficit() > 0)
                rows.entries.sortedByDescending { recent(it.value.first()) }
                else rows.entries.toList()
            for ((id, observations) in nominations) {
                if (id in disputed) continue
                val row = observations.first()
                val previous = pool[id]
                if (observations.any { it != row } || previous != null &&
                    (previous.artistId != row.artistId || previous.title != row.title ||
                        previous.artistName != row.artistName ||
                        !matches(row.genre) && !row.genre.isNullOrBlank() ||
                        previous.releaseDate != null && row.releaseDate != null && previous.releaseDate != row.releaseDate ||
                        previous.upc != null && row.upc != null && previous.upc != row.upc)
                ) {
                    pool.remove(id)
                    disputed += id
                    continue
                }
                if (!matches(row.genre) || !appleGenreEditorialDateAdmitted(row, date)) continue
                val recentRoom = recent(row) && recentDeficit() > 0 && pool.size < totalCap
                if (previous == null && added < 12 && (pool.size < historicalCap || recentRoom)) {
                    pool[id] = row
                    added++
                }
            }
            if (added == 0) empty++
            if (before != pool.keys.toList()) onProgress(pool.values.toList())
        }
        return AppleEditorialLoad.Success(
            pool.values.toList(), AppleEditorialReadState.POSSIBLY_TRUNCATED,
            AppleEditorialProbeReport(
                eligibleSeeds = 1 + anchors.size,
                probesMade = probes,
                matchingProducts = pool.size,
                withoutMatchingProducts = empty,
                failedRequests = failures,
                incompleteResponses = incomplete,
                budgetLimited = anchors.size > probes - 1,
                conflictingProducts = disputed.size,
            ),
        )
    }

    suspend fun discover(
        tag: String,
        seeds: List<AppleHomeEditorialSeed>,
        storefront: String = "br",
        onProgress: suspend (List<ItunesEditorialRelease>) -> Unit = {},
    ): AppleEditorialLoad {
        if (!AppleExploreGenrePolicy.supports(tag)) {
            return AppleEditorialLoad.Failure(ItunesCatalogFailure.INVALID_QUERY)
        }
        return when (val source = catalog.discover(
            seeds, storefront, maxProbes = 8,
            onProgress = { rows ->
                onProgress(rows.filter {
                    AppleExploreGenrePolicy.matches(tag, it.genre)
                })
            },
        )) {
            is AppleEditorialLoad.Failure -> source
            is AppleEditorialLoad.Success -> {
                val matched = source.releases.filter {
                    AppleExploreGenrePolicy.matches(tag, it.genre)
                }
                AppleEditorialLoad.Success(
                    matched,
                    when {
                        source.state == AppleEditorialReadState.POSSIBLY_TRUNCATED ->
                            AppleEditorialReadState.POSSIBLY_TRUNCATED
                        matched.isEmpty() -> AppleEditorialReadState.NOT_IN_STOREFRONT
                        else -> AppleEditorialReadState.COMPLETE
                    },
                    // Genre filtering can reject a perfectly valid Apple
                    // album. Report actual API yield, not only visible tiles.
                    probeReport = source.probeReport,
                )
            }
        }
    }
}
