package com.music.aria.ui.screens

import android.content.Context
import androidx.room.withTransaction
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebAudioPreviewUrl
import com.music.aria.data.catalog.provider.applemusicweb.activeAmsSmartPlaylistSample
import com.music.aria.data.catalog.provider.applemusicweb.activeAmsRatedSongMetadata
import com.music.aria.data.catalog.provider.applemusicweb.AMS_RATED_METADATA_MAX_IDS
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebArtworkUrl
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.data.listening.AmsRatedCatalogTrack
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.listening.PreparedCatalogRatingReceipt
import com.music.aria.data.listening.PreparedCatalogRelease
import com.music.aria.data.listening.RuleBasedRecordingCandidate
import com.music.aria.data.listening.SMART_PLAYLIST_ONLINE_LIMIT
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistSourceKind
import com.music.aria.data.listening.SmartPlaylistV2Query
import com.music.aria.data.listening.SmartPlaylistV2RuleEngine
import com.music.aria.data.listening.SmartPlaylistV2Sort
import com.music.aria.data.listening.normalizedSmartPlaylistText
import com.music.aria.data.listening.referencedPlaylistIds
import com.music.aria.data.listening.selectsOnlineCatalog
import com.music.aria.data.listening.isUnfilteredOnlineCatalog
import com.music.aria.data.model.Song
import com.music.aria.data.model.AmsPreviewRatingEvidence
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.ui.AppleMusicWebNativeRoute
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.ui.AppleMusicWebNativeDetail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** A conservative read boundary, not a hidden truncation before evaluating rules. */
private const val MAX_IDENTITY_CHECKS = 640
private const val KEY_BATCH = 400
private const val MAX_PROMOTION_EVIDENCE_ROWS = 1_500
private const val MAX_RATED_AMS_METADATA = 1_500
private const val MAX_NATIVE_RATING_INPUTS = 5_000
private const val GENRE_SEPARATOR = "\u001f"
// Native search and ordinary discovery use BR; foreign chart routes deliberately
// do not mix market-scoped identities into the BR playlist source.
internal const val AMS_SMART_PLAYLIST_STOREFRONT = "br"

internal enum class AmsSmartPlaylistUnavailable { SOURCE, BUDGET, CROSS_SOURCE_REFERENCE, LISTENING_SORT }
internal class AmsSmartPlaylistUnavailableException(val reason: AmsSmartPlaylistUnavailable) : IllegalStateException()

internal fun amsSmartPlaylistUnavailableText(reason: AmsSmartPlaylistUnavailable): String = when (reason) {
    AmsSmartPlaylistUnavailable.SOURCE -> "Ative o catálogo Apple Music para consultar esta playlist."
    AmsSmartPlaylistUnavailable.BUDGET -> "Há muitas faixas conhecidas para esta consulta. Restrinja a regra, por exemplo com Gênero = K-pop."
    AmsSmartPlaylistUnavailable.CROSS_SOURCE_REFERENCE -> "O catálogo online não pode ser combinado com uma referência a outra playlist."
    AmsSmartPlaylistUnavailable.LISTENING_SORT -> "A ordenação por histórico de escuta não está disponível para o catálogo online."
}

internal data class AmsSmartPlaylistRow(
    val reference: CatalogLibraryTrackReference,
    val title: String,
    val artist: String,
    val artwork: String?,
    val durationMs: Long?,
    val ratingId: String,
    val preview: Song?,
) {
    fun displayRow(): V2DisplayRow = V2DisplayRow(
        id = reference.externalId, title = title, artist = artist, durationMs = durationMs,
        localArtworkUri = artwork, onlineRatingId = ratingId,
    )
}

/** A native source row is a song identity, not a fabricated album or asset. */
internal fun randomAmsSmartPlaylistRows(
    market: String,
    admitted: List<AppleMusicWebItem>,
    limit: Int,
    seed: Int,
): List<AmsSmartPlaylistRow> {
    val exact = admitted.asSequence().filter { it.kind == AppleMusicWebKind.SONG && it.storefront == market }
        .mapNotNull { item ->
            val route = AmsPreviewRoute.fromScopedId(item.scopedId) ?: return@mapNotNull null
            val artist = item.artistName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = item.title.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ref = CatalogLibraryTrackReference(
                "apple_music_web", route.scopedId, title, artist,
                item.durationMillis?.takeIf { it > 0 }, IsrcNormalizer.normalize(item.isrc),
                item.albumName?.takeIf { it.isNotBlank() }, item.trackNumber?.takeIf { it > 0 },
                item.discNumber?.takeIf { it > 0 },
            )
            val image = appleMusicWebArtworkUrl(item.artworkUrl, 600)
            val exactAlbum = provenAmsRatingAlbumRoute(route.scopedId,
                item.albumId?.let { "apple_music_web:$market:album:$it" }, item.storeUrl)
            val preview = if (appleMusicWebAudioPreviewUrl(item.previewUrl) == null) null
                else Song(
                    videoId = route.scopedId, title = title, artist = artist, thumbnailUrl = image,
                    albumId = exactAlbum, albumName = ref.albumTitle.takeIf { exactAlbum != null },
                    isAudioPreview = true,
                    amsPreviewRatingEvidence = AmsPreviewRatingEvidence(
                        ref.albumTitle, ref.durationMs, ref.isrc, ref.trackNumber, ref.discNumber,
                    ),
                )
            AmsSmartPlaylistRow(ref, title, artist, image, ref.durationMs, route.scopedId, preview)
        }.groupBy { it.reference.externalId }
    return exact.values.mapNotNull { group ->
        // Keep exactly one native recording. An ID with contradictory facts
        // must not become whichever metadata row happened to arrive first.
        val matching = group.takeIf { it.map(AmsSmartPlaylistRow::reference).distinct().size == 1 }
            ?: return@mapNotNull null
        // Prefer an independently admitted sample, never manufacture a URL.
        matching.minWithOrNull(compareBy<AmsSmartPlaylistRow> { it.preview == null }
            .thenBy { it.artwork.orEmpty() }.thenBy { it.preview?.albumId.orEmpty() })
    }.sortedBy { it.reference.externalId }.shuffled(Random(seed))
        .take(limit.coerceIn(1, SMART_PLAYLIST_ONLINE_LIMIT))
}

private data class AmsSmartPlaylistScores(
    val values: Map<String, Double> = emptyMap(),
    val knownClears: Set<String> = emptySet(),
)

private data class AmsSmartPlaylistMember(
    val parent: AppleMusicWebItem,
    val item: AppleMusicWebItem,
    val track: NativeMetadataTrack,
    val reference: CatalogLibraryTrackReference,
) {
    fun ratedMetadata(ratingId: String, cachedSample: Boolean = false): AmsRatedCatalogTrack? {
        val route = AmsPreviewRoute.fromScopedId(reference.externalId) ?: return null
        val disc = reference.discNumber?.takeIf { it in 1..99 } ?: return null
        val position = reference.trackNumber?.takeIf { it in 1..999 } ?: return null
        fun safe(value: String?) = value?.takeIf { it.isNotBlank() && it.length <= 512 &&
            !it.contains("://") && it.none(Char::isISOControl) }
        val album = AppleMusicWebNativeRoute.parse(parent.scopedId)
            ?.takeIf { it.kind == AppleMusicWebKind.ALBUM && it.storefront == route.storefront } ?: return null
        return AmsRatedCatalogTrack(
            route.scopedId, ratingId, route.storefront, album.id,
            safe(reference.title) ?: return null, safe(reference.artist) ?: return null,
            safe(reference.albumTitle) ?: return null, safe(parent.artistName),
            parent.releaseDate?.takeIf { it.matches(Regex("[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?")) },
            reference.durationMs?.takeIf { it in 1L..86_400_000L },
            position, disc, reference.isrc, item.genreNames.mapNotNull { genre ->
                genre.normalizedSmartPlaylistText()?.takeIf { safe(it) != null && it.length <= 100 }
            }.distinct().take(16).joinToString(GENRE_SEPARATOR, prefix = GENRE_SEPARATOR, postfix = GENRE_SEPARATOR),
            cachedSample || appleMusicWebAudioPreviewUrl(item.previewUrl) != null,
        )
    }
}

private fun AmsRatedCatalogTrack.toMember(): AmsSmartPlaylistMember? {
    val route = AmsPreviewRoute.fromScopedId(sourceId)?.takeIf { it.storefront == storefront } ?: return null
    val owner = AppleMusicWebNativeRoute.parse("apple_music_web:$storefront:album:$albumId") ?: return null
    val parent = AppleMusicWebItem(owner.id, AppleMusicWebKind.ALBUM, storefront, albumTitle,
        artistName = albumArtist, releaseDate = date)
    val item = AppleMusicWebItem(route.id, AppleMusicWebKind.SONG, storefront, title, artistName = artist,
        albumId = albumId, albumName = albumTitle, discNumber = discNumber, trackNumber = trackNumber,
        durationMillis = durationMs, isrc = isrc,
        genreNames = genres.split(GENRE_SEPARATOR).filter(String::isNotBlank))
    val track = NativeMetadataTrack(
        key = sourceId, title = title, credit = artist, trackNumber = trackNumber, discNumber = discNumber,
        durationMs = durationMs, hasAudioPreview = hasPreview, recordingIsrc = isrc, albumTitle = albumTitle,
    )
    val ref = amsDetailRatingReference(track) ?: return null
    return AmsSmartPlaylistMember(parent, item, track, ref)
}

private suspend fun ListeningEventDatabase.rememberLiveRatedAmsTracks(rows: List<AmsRatedCatalogTrack>) {
    if (rows.isEmpty()) return
    val dao = amsRatedCatalogTrackDao()
    dao.removeOrphans()
    val existing = rows.map { it.sourceId }.distinct().chunked(KEY_BATCH).flatMap { dao.existing(it) }
        .associateBy { it.sourceId }
    val room = (MAX_RATED_AMS_METADATA - dao.count()).coerceAtLeast(0)
    val incoming = rows.distinctBy { it.sourceId }
    val keep = incoming.filter { it.sourceId in existing } + incoming.filter { it.sourceId !in existing }.take(room)
    val changed = keep.map { row ->
        val old = existing[row.sourceId]
        // A later observation of an existing scoped note must not replace
        // an independently proven, still-current canonical rating owner.
        if (row.ratingId == row.sourceId && old != null && old.ratingId != row.sourceId)
            row.copy(ratingId = old.ratingId)
        else row
    }.filter { it != existing[it.sourceId] }
    if (changed.isNotEmpty()) dao.upsert(changed)
    if (incoming.size != keep.size) Diagnostics.event(category = DiagnosticCategory.CATALOG,
        name = "smart_playlist_ams_anchor_budget_v1", metadata = mapOf("notRetained" to (incoming.size - keep.size).toString()))
}

private data class AmsSmartPlaylistRelease(
    val detail: AppleSharedDetail,
    val members: List<AmsSmartPlaylistMember>,
) {
    val refs = members.map { it.reference }
    val full = detail.amsPreparedReleaseRating
    val individual = detail.amsIndividualReleaseRating
    val folderTitle = full?.folderTitle ?: individual?.folderTitle
    val aliases = refs.mapNotNull { ref -> folderTitle?.let { ref.copy(albumTitle = it) } } +
        individual?.portable?.drafts.orEmpty()
    val folderKeys = listOfNotNull(full?.lookupKey, full?.exactLookupKey, full?.vocalPrefix?.lookupKey,
        full?.vocalPrefix?.exactLookupKey)
}

private fun AppleMusicWebAlbum.admittedProjection(): AmsSmartPlaylistRelease? {
    if (possiblyTruncated || identity.trackCount != tracks.size) return null
    val detail = appleMusicWebAsSharedDetail(identity.scopedId, AppleMusicWebNativeDetail.Album(this)) ?: return null
    val sourceTracks = tracks.associateBy { it.scopedId }
    val members = detail.metadataTracks.mapNotNull { track ->
        val item = sourceTracks[track.key] ?: return@mapNotNull null
        val ref = amsDetailRatingReference(track) ?: return@mapNotNull null
        // The admission cache has an exact, non-contradictory complete track relationship.
        // Never fill the rating album from parent text if the existing adapter withheld it.
        if (ref.albumTitle == null) null else AmsSmartPlaylistMember(identity, item, track, ref)
    }
    return AmsSmartPlaylistRelease(detail, members)
}

private fun CatalogLibraryTrackReference.ratingKey(): String? =
    SymfoniumCatalogRatingEvidence.matchKey(title, artist, albumTitle)

private fun <T> SmartPlaylistRule.mandatoryComparison(
    field: SmartPlaylistRuleField, transform: (SmartPlaylistRule.Comparison) -> T?,
): T? = when (this) {
    is SmartPlaylistRule.Comparison -> if (this.field == field) transform(this) else null
    is SmartPlaylistRule.Group -> if (join == SmartPlaylistRuleJoin.ALL) children.firstNotNullOfOrNull {
        it.mandatoryComparison(field, transform)
    } else null
    else -> null
}

/** Only a positive mandatory genre may be pushed down. OR / NOT / substring stay in the evaluator. */
internal fun amsSmartPlaylistExactGenre(query: SmartPlaylistV2Query): String? =
    query.rules.mandatoryComparison(SmartPlaylistRuleField.GENRE) { clause ->
        if (clause.operator == SmartPlaylistRuleOperator.EQUAL) clause.textValue.normalizedSmartPlaylistText()
        else null
    }

private val ratingSorts = setOf(SmartPlaylistV2Sort.RATING_ASC, SmartPlaylistV2Sort.RATING_DESC,
    SmartPlaylistV2Sort.LOCAL_RATING_OLDEST, SmartPlaylistV2Sort.LOCAL_RATING_NEWEST)

/** If a not-rated record can satisfy any understood branch, do not prune it. */
internal fun SmartPlaylistRule.requiresCurrentNativeRating(): Boolean = when (this) {
    is SmartPlaylistRule.Comparison -> field in setOf(SmartPlaylistRuleField.EXPLICIT_RATING,
        SmartPlaylistRuleField.DAYS_SINCE_LOCAL_RATING) && operator in setOf(
        SmartPlaylistRuleOperator.IS_PRESENT, SmartPlaylistRuleOperator.EQUAL,
        SmartPlaylistRuleOperator.NOT_EQUAL, SmartPlaylistRuleOperator.GREATER_THAN,
        SmartPlaylistRuleOperator.GREATER_OR_EQUAL, SmartPlaylistRuleOperator.LESS_THAN,
        SmartPlaylistRuleOperator.LESS_OR_EQUAL,
    )
    is SmartPlaylistRule.Group -> when (join) {
        SmartPlaylistRuleJoin.ALL -> children.any { it.requiresCurrentNativeRating() }
        SmartPlaylistRuleJoin.ANY -> children.isNotEmpty() && children.all { it.requiresCurrentNativeRating() }
    }
    // NOT / IS_MISSING can match explicit CLEAR, and a cross-reference is
    // rejected independently by the online-source query.
    is SmartPlaylistRule.Not, is SmartPlaylistRule.Reference -> false
}

internal typealias AmsRatedMetadataReader = suspend (
    owner: ProviderPolicyGate, market: String, ids: List<String>, allowNetwork: Boolean,
) -> Map<String, AppleMusicWebItem>

private fun AppleMusicWebItem.toRatedMember(market: String): AmsSmartPlaylistMember? {
    if (kind != AppleMusicWebKind.SONG || storefront != market) return null
    val song = AmsPreviewRoute.fromScopedId(scopedId) ?: return null
    val parentRoute = provenAmsRatingAlbumRoute(song.scopedId,
        albumId?.let { "apple_music_web:$market:album:$it" }, storeUrl) ?: return null
    val album = AppleMusicWebNativeRoute.parse(parentRoute) ?: return null
    val artist = artistName?.takeIf { it.isNotBlank() } ?: return null
    val albumTitle = albumName?.takeIf { it.isNotBlank() } ?: return null
    if (title.isBlank()) return null
    val ref = CatalogLibraryTrackReference("apple_music_web", song.scopedId, title, artist,
        durationMillis, IsrcNormalizer.normalize(isrc), albumTitle, trackNumber, discNumber)
    val parent = AppleMusicWebItem(album.id, AppleMusicWebKind.ALBUM, market, albumTitle)
    val track = NativeMetadataTrack(song.scopedId, title, artist, trackNumber = trackNumber,
        discNumber = discNumber, albumTitle = albumTitle, durationMs = durationMillis,
        artworkUri = appleMusicWebArtworkUrl(artworkUrl, 600),
        hasAudioPreview = appleMusicWebAudioPreviewUrl(previewUrl) != null, recordingIsrc = ref.isrc)
    return AmsSmartPlaylistMember(parent, this, track, ref)
}

private fun AmsSmartPlaylistMember.completeFromSameNativeSong(other: AmsSmartPlaylistMember?): AmsSmartPlaylistMember {
    if (other == null || parent.id != other.parent.id) return this
    val left = reference
    val right = other.reference
    fun disagrees(a: Any?, b: Any?) = a != null && b != null && a != b
    if (left.externalId != right.externalId ||
        SymfoniumCatalogRatingEvidence.identityText(left.title) != SymfoniumCatalogRatingEvidence.identityText(right.title) ||
        SymfoniumCatalogRatingEvidence.identityText(left.artist) != SymfoniumCatalogRatingEvidence.identityText(right.artist) ||
        disagrees(left.trackNumber, right.trackNumber) || disagrees(left.discNumber, right.discNumber) ||
        disagrees(left.isrc, right.isrc)) return this
    return copy(
        item = if (item.genreNames.isEmpty()) item.copy(genreNames = other.item.genreNames) else item,
        track = track.copy(artworkUri = track.artworkUri ?: other.track.artworkUri,
            hasAudioPreview = track.hasAudioPreview || other.track.hasAudioPreview),
    )
}

private fun SmartPlaylistRule.mentionsRating(): Boolean = when (this) {
    is SmartPlaylistRule.Comparison -> field == SmartPlaylistRuleField.EXPLICIT_RATING ||
        field == SmartPlaylistRuleField.DAYS_SINCE_LOCAL_RATING
    is SmartPlaylistRule.Group -> children.any { it.mentionsRating() }
    is SmartPlaylistRule.Not -> child.mentionsRating()
    is SmartPlaylistRule.Reference -> false
}

/**
 * Rating predicates start from current first-party notes plus already verified
 * AMS IDs. Only missing metadata may use bounded exact public catalog reads;
 * never discover, sample, or try to recover a private backup key here.
 */
internal suspend fun previewAmsSmartPlaylist(
    context: Context,
    query: SmartPlaylistV2Query,
    cachedCatalog: AmsSmartPlaylistCatalog? = null,
    listeningDatabase: ListeningEventDatabase? = null,
    canonicalDatabase: CanonicalCatalogDatabase? = null,
    currentGate: () -> ProviderPolicyGate? = ProviderRuntime::gateOrNull,
    activeSample: suspend (String) -> List<AppleMusicWebItem> = { market ->
        activeAmsSmartPlaylistSample(context, market)
    },
    ratedMetadataReader: AmsRatedMetadataReader? =
        if (cachedCatalog == null) ::activeAmsRatedSongMetadata else null,
    allowRatingDiscovery: Boolean = true,
): List<AmsSmartPlaylistRow> = withContext(Dispatchers.IO) {
    require(query.rules.selectsOnlineCatalog())
    val ratingPredicate = query.rules.mentionsRating()
    if (ratingPredicate) Diagnostics.event(category = DiagnosticCategory.CATALOG, name = "smart_playlist_ams_preview_v1",
        metadata = mapOf("state" to "started"))
    fun unavailable(reason: AmsSmartPlaylistUnavailable): Nothing {
        Diagnostics.event(category = DiagnosticCategory.CATALOG, name = "smart_playlist_ams_preview_v1",
            metadata = mapOf("state" to reason.name.lowercase(java.util.Locale.ROOT)))
        throw AmsSmartPlaylistUnavailableException(reason)
    }
    if (query.rules.referencedPlaylistIds().isNotEmpty()) {
        unavailable(AmsSmartPlaylistUnavailable.CROSS_SOURCE_REFERENCE)
    }
    val owner = currentGate()
    val lease = ProviderReadLease.acquire(owner, listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
    )) ?: unavailable(AmsSmartPlaylistUnavailable.SOURCE)
    fun checkLease() {
        ensureActive()
        if (!lease.isCurrent() || currentGate() !== owner) unavailable(AmsSmartPlaylistUnavailable.SOURCE)
    }
    checkLease()
    if (query.rules.isUnfilteredOnlineCatalog()) {
        val sample = activeSample(AMS_SMART_PLAYLIST_STOREFRONT)
        checkLease()
        return@withContext randomAmsSmartPlaylistRows(
            AMS_SMART_PLAYLIST_STOREFRONT, sample, query.limit, query.randomSeed,
        )
    }
    if (query.sort in setOf(
            SmartPlaylistV2Sort.COMPLETIONS_ASC, SmartPlaylistV2Sort.COMPLETIONS_DESC,
            SmartPlaylistV2Sort.LAST_AUDIBLE_ASC, SmartPlaylistV2Sort.LAST_AUDIBLE_DESC,
        )) unavailable(AmsSmartPlaylistUnavailable.LISTENING_SORT)
    val genre = amsSmartPlaylistExactGenre(query)
    val listening = listeningDatabase ?: ListeningEventDatabase.get(context)
    val nativeCatalog = cachedCatalog ?: AmsSmartPlaylistCatalog.get(context)
    val catalog = canonicalDatabase ?: CanonicalCatalogDatabase.get(context)
    val requiresRating = query.rules.requiresCurrentNativeRating()
    // Read first-party notes before any genre intersection or provider request.
    val rated = if (ratingPredicate) listening.recordingRatingDao().ratedRecordings(MAX_NATIVE_RATING_INPUTS + 1)
        else emptyList()
    if (rated.size > MAX_NATIVE_RATING_INPUTS) unavailable(AmsSmartPlaylistUnavailable.BUDGET)
    val ratingMetadata = listening.amsRatedCatalogTrackDao().live(
        AMS_SMART_PLAYLIST_STOREFRONT, null, MAX_RATED_AMS_METADATA + 1,
    )
    if (ratingMetadata.size > MAX_RATED_AMS_METADATA)
        unavailable(AmsSmartPlaylistUnavailable.BUDGET)
    val snapshot = if (requiresRating) AmsSmartPlaylistCatalog.Snapshot(emptyList(), emptySet(), false)
        else nativeCatalog.read(exactGenre = genre, storefront = AMS_SMART_PLAYLIST_STOREFRONT)
    if (snapshot.budgetExceeded) unavailable(AmsSmartPlaylistUnavailable.BUDGET)
    val releases = snapshot.albums.mapNotNull { it.admittedProjection() }
    val universe = releases.flatMap { it.members }.groupBy { it.reference.externalId }
    // One scoped song and one claimed parent only. A conflicting duplicate
    // cannot be made unique by whichever album/genre was encountered first.
    val cachedMembers = universe.values.mapNotNull { duplicates -> duplicates.distinct().singleOrNull() }
    val byScope = cachedMembers.associateBy { it.reference.externalId }
    val retained = ratingMetadata.mapNotNull { stored ->
        val row = stored.toMember() ?: return@mapNotNull null
        val live = byScope[stored.sourceId]
        // A refreshed storefront must not attach a durable rating to a subtly
        // different song/position sharing a stale native ID. Use cold anchors
        // only when recent metadata did not contradict them.
        if (stored.sourceId !in universe || (live != null &&
                live.parent.id == row.parent.id && live.reference == row.reference)) stored to row else null
    }.associateBy({ it.first.sourceId }, { it })
    val requested = linkedSetOf<String>()
    val aliasSubjects = rated.map { it.recordingId }.filter { AmsPreviewRoute.fromScopedId(it) == null }
    val eligibleCanonical = if (ratingPredicate) {
        val links = mutableListOf<String>()
        for (chunk in aliasSubjects.chunked(KEY_BATCH)) {
            checkLease()
            links += catalog.catalogDao().ratedAmsSourceLinks(chunk, MAX_RATED_AMS_METADATA + 1 - links.size)
                .map { it.externalId }
            if (links.size > MAX_RATED_AMS_METADATA)
                unavailable(AmsSmartPlaylistUnavailable.BUDGET)
        }
        links
    } else emptyList()
    val nativeScopes = (rated.map { it.recordingId } + eligibleCanonical + ratingMetadata.map { it.sourceId })
        .mapNotNull { AmsPreviewRoute.fromScopedId(it) }
        .filter { it.storefront == AMS_SMART_PLAYLIST_STOREFRONT }.map { it.scopedId }.toSet()
    val structural = nativeScopes.filter { it !in retained && it !in universe }
    if (ratedMetadataReader != null && allowRatingDiscovery && structural.size > AMS_RATED_METADATA_MAX_IDS)
        unavailable(AmsSmartPlaylistUnavailable.BUDGET)
    requested += structural
    // Artwork is literal signed/validated public source metadata, not a
    // title lookup. Always prioritize rows missing structural evidence.
    requested += nativeScopes.filter { id ->
        val candidate = byScope[id] ?: retained[id]?.second
        candidate != null && (candidate.track.artworkUri == null || candidate.item.genreNames.isEmpty())
    }
    val fetched = if (owner != null && ratingPredicate && ratedMetadataReader != null && requested.isNotEmpty())
        ratedMetadataReader(owner, AMS_SMART_PLAYLIST_STOREFRONT,
            requested.map { it.substringAfterLast(':') }, allowRatingDiscovery).values
            .mapNotNull { it.toRatedMember(AMS_SMART_PLAYLIST_STOREFRONT) }
            .filter { it.reference.externalId in requested }.associateBy { it.reference.externalId }
    else emptyMap()
    val existingMembers = cachedMembers + retained.values.map { it.second }.filter { it.reference.externalId !in universe }
    val members = (existingMembers.map { it.completeFromSameNativeSong(fetched[it.reference.externalId]) } +
        fetched.values.filter { it.reference.externalId !in retained && it.reference.externalId !in universe })
        .filter { row -> genre == null || row.item.genreNames.any { it.normalizedSmartPlaylistText() == genre } }
    checkLease()
    var scores = AmsSmartPlaylistScores()
    var timestamps = emptyMap<String, Long>()
    var ratingIds = emptyMap<String, String>()
    var canonicalsByScope = retained.values.mapNotNull { (rating, _) ->
        rating.ratingId.takeIf { it != rating.sourceId }?.let { rating.sourceId to it }
    }.toMap()
    val refs = members.map { it.reference }
    var identityChecks = 0
    if (members.isNotEmpty() && (query.sort in ratingSorts || query.rules.mentionsRating())) {
        val ids = refs.map { it.externalId }.toSet()
        val knownIdentityIds = refs.map { it.externalId }.chunked(KEY_BATCH).flatMap { batch ->
            checkLease()
            catalog.catalogDao().linkedAmsRecordingIds(batch) +
                catalog.catalogDao().knownLocalRecordingEvidenceValues("verified-provider:apple_music_web", batch)
        }.toHashSet()
        val knownIsrcs = refs.mapNotNull { it.isrc }.distinct().chunked(KEY_BATCH).flatMap { batch ->
            checkLease()
            catalog.catalogDao().knownLocalRecordingEvidenceValues("isrc", batch)
        }.toHashSet()
        val checkRefs = refs.filter { it.externalId in knownIdentityIds || it.isrc in knownIsrcs }
        if (checkRefs.size > MAX_IDENTITY_CHECKS) unavailable(AmsSmartPlaylistUnavailable.BUDGET)
        identityChecks = checkRefs.size
        val resolved = CatalogLibraryLocalIdentityRepository(catalog).resolveAmsRatingEvidence(checkRefs)
        // Unselected evidence cannot authorize fallback. Exact AMS-scope
        // manual notes also work when no local identity was available.
        val identities = checkRefs.map { it.externalId }.zip(resolved).toMap()
        canonicalsByScope = canonicalsByScope.filterKeys { identities[it]?.blocksPreparedRating != true } +
            identities.mapNotNull { (id, evidence) ->
            evidence.recordingId?.let { id to it }
        }.toMap()
        val retainedRatingIds = retained.values.map { it.first.ratingId }
        val explicitIds = (ids + resolved.mapNotNull { it.recordingId } + retainedRatingIds).toList()
        val (current, explicit) = listening.withTransaction {
            val dao = listening.recordingRatingDao()
            val readValues = explicitIds.chunked(KEY_BATCH).flatMap { checkLease(); dao.currentRatingsForIds(it) }
            val readExplicit = explicitIds.chunked(KEY_BATCH).flatMap { checkLease(); dao.explicitRatingIdsFor(it) }
            readValues.associateBy { it.recordingId } to readExplicit.toSet()
        }
        val nativeRatingIds = linkedMapOf<String, String>()
        val manual = linkedMapOf<String, Double>()
        val clears = hashSetOf<String>()
        val manualTimestamps = linkedMapOf<String, Long>()
        for ((id, identity) in refs.associate { it.externalId to identities[it.externalId] }) {
            val anchor = retained[id]?.first?.ratingId
            val canonical = identity?.recordingId ?: anchor?.takeIf { it != id && identity?.blocksPreparedRating != true }
            val authoritative = when {
                canonical != null && canonical in explicit -> canonical
                id in explicit -> id
                else -> null
            } ?: continue
            nativeRatingIds[id] = authoritative
            val score = current[authoritative]
            if (score == null) clears += id else {
                manual[id] = score.ratingValue
                manualTimestamps[id] = score.ratedAtEpochMs
            }
        }
        scores = AmsSmartPlaylistScores(manual, clears)
        timestamps = manualTimestamps
        ratingIds = nativeRatingIds
    }
    val byId = members.associateBy { it.reference.externalId }
    val evaluated = SmartPlaylistV2RuleEngine().preview(
        members.map { row ->
            val id = row.reference.externalId
            val score = scores.values[id]
            val source = row.item
            RuleBasedRecordingCandidate(
                recordingId = id, explicitRating = score, audibleCompletions = 0, lastAudibleAtEpochMs = null,
                durationMs = row.reference.durationMs, available = true,
                ratingEvidenceUnknown = score == null && id !in scores.knownClears,
                title = row.reference.title, artistDisplay = row.reference.artist,
                sourceKinds = setOf(SmartPlaylistSourceKind.ONLINE_CATALOG),
                releaseTitles = listOf(row.parent.title),
                albumArtistNames = listOfNotNull(row.parent.artistName),
                albumArtistEvidenceUnknown = row.parent.artistName.isNullOrBlank(),
                trackArtistNames = listOfNotNull(source.artistName),
                trackArtistEvidenceUnknown = source.artistName.isNullOrBlank(),
                trackNumbers = listOfNotNull(row.reference.trackNumber),
                trackNumberEvidenceUnknown = row.reference.trackNumber == null,
                discNumbers = listOfNotNull(row.reference.discNumber),
                discNumberEvidenceUnknown = row.reference.discNumber == null,
                releaseYears = listOfNotNull(row.parent.releaseDate?.take(4)?.toIntOrNull()),
                releaseYearEvidenceUnknown = row.parent.releaseDate.isNullOrBlank(),
                genres = source.genreNames,
                genreEvidenceUnknown = source.genreNames.isEmpty(),
                localRatingUpdatedAtEpochMs = timestamps[id],
                localRatingDateEvidenceKnown = id in timestamps || id in scores.knownClears,
                canonicalReleaseIds = listOf(row.parent.scopedId),
                hasReleaseArtworkReference = row.track.artworkUri != null,
                listeningEvidenceUnknown = true,
            )
        },
        // Catalog read already caps candidate rows. Do not spend the user's
        // limit before sorting, then excluding verified duplicate recordings.
        query.copy(limit = byId.size.coerceAtLeast(1)),
    ).asSequence().distinctBy { canonicalsByScope[it.recordingId] ?: it.recordingId }
        .take(query.limit.coerceAtMost(SMART_PLAYLIST_ONLINE_LIMIT)).toList()
    checkLease()
    Diagnostics.event(category = DiagnosticCategory.CATALOG, name = "smart_playlist_ams_preview_v1",
        metadata = mapOf("state" to when {
            refs.isEmpty() -> "no_candidates"
            evaluated.isEmpty() -> "no_matches"
            else -> "evaluated"
        }, "cachedTracks" to refs.size.toString(), "identityChecks" to identityChecks.toString(),
            "nativeRatingRows" to scores.values.size.toString(), "nativeRatingInputs" to rated.size.toString(),
            "metadataRequested" to requested.size.toString(), "metadataReturned" to fetched.size.toString(),
            "matchedTracks" to evaluated.size.toString()))
    evaluated.map { match ->
        val member = byId.getValue(match.recordingId)
        AmsSmartPlaylistRow(
            member.reference, member.track.title, member.track.credit.orEmpty(),
            member.track.artworkUri, member.track.durationMs,
            ratingIds[match.recordingId] ?: match.recordingId,
            amsHeldPreviewSong(member.track.copy(hasAudioPreview = member.track.hasAudioPreview ||
                match.recordingId in snapshot.previewTrackIds ||
                (match.recordingId !in universe && retained[match.recordingId]?.first?.hasPreview == true)),
                member.parent.scopedId),
        )
    }
}

private fun projectAmsSmartPlaylistPreparedRatings(
    releases: List<AmsSmartPlaylistRelease>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    notes: List<PreparedCatalogRating>,
    folders: List<PreparedCatalogRelease>,
    explicit: Set<String>,
): Map<String, PreparedCatalogRating> {
    val notesByKey = notes.groupBy { it.matchKey }
    if (notesByKey.isEmpty()) return emptyMap()
    val byFolderKey = folders.groupBy { it.lookupKey }
    val exact = PreparedAmsRatingProjection.project(releases.flatMap { it.refs }, identities, notes, explicit).evidence
    val collisions = (releases.flatMap { it.refs + it.aliases }).asSequence()
        .mapNotNull { ref -> ref.ratingKey()?.takeIf(notesByKey::containsKey)?.let { it to ref.externalId } }
        .groupBy({ it.first }, { it.second })
        .values.filter { it.distinct().size > 1 }.flatten().toSet()
    val aliasIdentity = identities.filterKeys { it !in collisions }
    val alias = linkedMapOf<String, PreparedCatalogRating>()
    for (release in releases) {
        val localRefs = release.refs
        val direct = localRefs.mapNotNull { it.ratingKey() }.distinct().flatMap { notesByKey[it].orEmpty() }
        val alternatives = release.aliases.mapNotNull { it.ratingKey() }.distinct().flatMap { notesByKey[it].orEmpty() }
        if (alternatives.isEmpty()) continue
        val full = release.full
        val proof = AmsPreparedReleaseFolders(
            full?.lookupKey?.let(byFolderKey::get).orEmpty(), full?.exactLookupKey?.let(byFolderKey::get).orEmpty(),
            full?.vocalPrefix?.lookupKey?.let(byFolderKey::get).orEmpty(), full?.vocalPrefix?.exactLookupKey?.let(byFolderKey::get).orEmpty(),
        )
        if (proof.hasEditionEvidence) {
            alias += full?.evidence(localRefs, proof.full, proof.exactFull, direct, alternatives,
                aliasIdentity, explicit, proof.vocals, proof.exactVocals).orEmpty()
        } else {
            val individual = release.individual
            alias += individual?.portable?.evidence(localRefs, direct, alternatives, aliasIdentity, explicit).orEmpty()
            alias += individual?.evidence(localRefs, direct, alternatives, aliasIdentity, explicit).orEmpty()
        }
    }
    return alias + exact
}

internal data class AmsPreparedRatingPromotion(
    val sourceId: String,
    val canonicalId: String?,
    val note: PreparedCatalogRating,
    val metadata: AmsRatedCatalogTrack? = null,
)

internal data class AmsPreparedRatingPromotionResult(val saved: Int, val shadowed: Int)

/** Only after an explicit native metadata rating has been committed. */
internal suspend fun retainMetadataForRatedAmsSong(context: Context, recordingId: String) {
    val route = AmsPreviewRoute.fromScopedId(recordingId) ?: return
    val owner = ProviderRuntime.gateOrNull()
    val lease = ProviderReadLease.acquire(owner, listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
    )) ?: return
    val snapshot = AmsSmartPlaylistCatalog.get(context).readKnownSongAlbum(route.storefront, route.id)
    val member = snapshot.albums.singleOrNull()?.admittedProjection()?.members
        ?.singleOrNull { it.reference.externalId == recordingId } ?: return
    val anchor = member.ratedMetadata(recordingId, cachedSample = recordingId in snapshot.previewTrackIds) ?: return
    val db = ListeningEventDatabase.get(context)
    db.withTransaction {
        if (lease.isCurrent() && ProviderRuntime.gateOrNull() === owner &&
            db.recordingRatingDao().current(recordingId) != null) {
            db.rememberLiveRatedAmsTracks(listOf(anchor))
            if (!lease.isCurrent() || ProviderRuntime.gateOrNull() !== owner) throw AmsPromotionSourceExpired()
        }
    }
}

/** The same proof governs browsing admission and the bounded local restore cohort. */
internal suspend fun promoteAmsPreparedRatings(
    context: Context,
    albums: List<AppleMusicWebAlbum>,
    current: () -> Boolean,
    listeningDatabase: ListeningEventDatabase? = null,
    canonicalDatabase: CanonicalCatalogDatabase? = null,
    restoreKeys: Set<Pair<String, String>>? = null,
    cachedSampleIds: Set<String> = emptySet(),
): AmsPreparedRatingPromotionResult = withContext(Dispatchers.IO) {
    val db = listeningDatabase ?: ListeningEventDatabase.get(context)
    val dao = db.preparedCatalogRatingDao()
    val maxAlbums = if (restoreKeys == null) AMS_ARCHIVE_RELEASE_BATCH else AmsSmartPlaylistCatalog.MAX_READ_ALBUMS
    if (!current() || albums.size !in 1..maxAlbums ||
        (restoreKeys != null && (restoreKeys.isEmpty() || albums.sumOf { it.tracks.size } > AmsSmartPlaylistCatalog.MAX_READ_TRACKS))) {
        return@withContext AmsPreparedRatingPromotionResult(0, 0)
    }
    val releases = albums.mapNotNull { it.admittedProjection() }
    val members = releases.flatMap { it.members }.groupBy { it.reference.externalId }.values
        .mapNotNull { it.distinct().singleOrNull() }.associateBy { it.reference.externalId }
    // Already-native scoped ratings use this exact admitted metadata too,
    // even if there were never any Symfonium notes on this device.
    if (restoreKeys == null) db.withTransaction {
        val recording = db.recordingRatingDao()
        val rated = members.keys.toList().chunked(KEY_BATCH).flatMap {
            recording.currentRatingsForIds(it)
        }.mapNotNull { score -> members[score.recordingId]?.ratedMetadata(score.recordingId) }
        if (current()) {
            db.rememberLiveRatedAmsTracks(rated)
            if (!current()) throw AmsPromotionSourceExpired()
        }
    }
    if (!current() || !dao.hasAnyPending()) return@withContext AmsPreparedRatingPromotionResult(0, 0)
    val refs = members.values.map { it.reference }
    val keys = (refs + releases.flatMap { it.aliases }).mapNotNull { it.ratingKey() }.distinct()
    val folderKeys = releases.flatMap { it.folderKeys }.distinct()
    val notes = keys.chunked(KEY_BATCH).flatMap {
        ensureActive()
        if (!current()) return@withContext AmsPreparedRatingPromotionResult(0, 0)
        val bounded = dao.findBoundedByKeys(it, MAX_PROMOTION_EVIDENCE_ROWS + 1)
        if (bounded.size > MAX_PROMOTION_EVIDENCE_ROWS) return@withContext AmsPreparedRatingPromotionResult(0, 0)
        bounded
    }
    if (notes.isEmpty() || notes.size > MAX_PROMOTION_EVIDENCE_ROWS) return@withContext AmsPreparedRatingPromotionResult(0, 0)
    val preparedKeys = notes.mapTo(hashSetOf()) { it.matchKey }
    val potential = (refs + releases.flatMap { it.aliases })
        .filter { it.ratingKey() in preparedKeys }.mapTo(hashSetOf()) { it.externalId }
    // A missing position can be useful for a display hint but cannot assign
    // durable native ownership to a previously unresolved note.
    val selected = refs.filter { it.externalId in potential &&
        (it.trackNumber ?: 0) > 0 && (it.discNumber ?: 0) > 0 }
    if (selected.isEmpty() || selected.size > MAX_IDENTITY_CHECKS)
        return@withContext AmsPreparedRatingPromotionResult(0, 0)
    val folders = folderKeys.chunked(KEY_BATCH).flatMap {
        ensureActive()
        if (!current()) return@withContext AmsPreparedRatingPromotionResult(0, 0)
        val bounded = db.preparedCatalogReleaseDao().findBoundedByKeys(it, MAX_PROMOTION_EVIDENCE_ROWS + 1)
        if (bounded.size > MAX_PROMOTION_EVIDENCE_ROWS) return@withContext AmsPreparedRatingPromotionResult(0, 0)
        bounded
    }
    if (folders.size > MAX_PROMOTION_EVIDENCE_ROWS) return@withContext AmsPreparedRatingPromotionResult(0, 0)
    val identities = selected.map { it.externalId }.zip(
        CatalogLibraryLocalIdentityRepository(canonicalDatabase ?: CanonicalCatalogDatabase.get(context))
            .resolveAmsRatingEvidence(selected),
    ).toMap()
    val proven = projectAmsSmartPlaylistPreparedRatings(releases, identities, notes, folders, emptySet())
    val selectedById = selected.associateBy { it.externalId }
    val positional = proven.mapNotNull { (id, note) ->
        val ref = selectedById[id] ?: return@mapNotNull null
        if (ref.trackNumber != note.trackNumber || ref.discNumber != (note.discNumber ?: 1)) return@mapNotNull null
        val canonical = identities[id]?.recordingId
        AmsPreparedRatingPromotion(id, canonical, note, members[id]?.ratedMetadata(canonical ?: id,
            cachedSample = id in cachedSampleIds))
    }
    applyAmsPreparedRatingPromotions(db, positional, current = current, restoreKeys = restoreKeys)
}

/** Consume only the exact current prepared row. A conflict never gets a receipt.
 * Explicit SET/CLEAR is checked inside the same transaction as the import and
 * takes precedence, including a manual edit racing the native proof computation. */
internal suspend fun applyAmsPreparedRatingPromotions(
    db: ListeningEventDatabase,
    proposed: List<AmsPreparedRatingPromotion>,
    current: () -> Boolean,
    nowMs: Long = System.currentTimeMillis(),
    restoreKeys: Set<Pair<String, String>>? = null,
): AmsPreparedRatingPromotionResult {
    require(nowMs >= 0)
    val uniquePaths = proposed.groupBy { it.note.matchKey to it.note.pathKey }.values
        .mapNotNull { group -> group.distinct().singleOrNull() }
    val candidates = uniquePaths.groupBy { it.canonicalId ?: it.sourceId }.values
        .mapNotNull { it.singleOrNull() }
        .filter { restoreKeys == null || (it.note.matchKey to it.note.pathKey) in restoreKeys }
    if (candidates.isEmpty() || !current()) return AmsPreparedRatingPromotionResult(0, 0)
    return db.withTransaction {
        val prepared = db.preparedCatalogRatingDao()
        val rating = db.recordingRatingDao()
        val keys = candidates.map { it.note.matchKey }.distinct()
        val live = linkedSetOf<PreparedCatalogRating>()
        for (batch in keys.chunked(KEY_BATCH)) {
            val rows = prepared.findBoundedByKeys(batch, MAX_PROMOTION_EVIDENCE_ROWS + 1)
            if (rows.size > MAX_PROMOTION_EVIDENCE_ROWS || live.size + rows.size > MAX_PROMOTION_EVIDENCE_ROWS)
                return@withTransaction AmsPreparedRatingPromotionResult(0, 0)
            live += rows
        }
        val ids = candidates.flatMap { listOfNotNull(it.sourceId, it.canonicalId) }.distinct()
        val explicit = ids.chunked(KEY_BATCH).flatMap { rating.explicitRatingIdsFor(it) }.toHashSet()
        val currentlyRated = ids.chunked(KEY_BATCH).flatMap { rating.currentRatingsForIds(it) }
            .mapTo(hashSetOf()) { it.recordingId }
        val anchors = mutableListOf<AmsRatedCatalogTrack>()
        var saved = 0
        var shadowed = 0
        for ((sourceId, canonicalId, note, metadata) in candidates) {
            currentCoroutineContext().ensureActive()
            if (!current()) throw AmsPromotionSourceExpired()
            if (note !in live) continue
            val receipt = PreparedCatalogRatingReceipt(note.matchKey, note.pathKey)
            if (prepared.recordReceipt(receipt) == -1L) continue
            check(prepared.removePending(note.matchKey, note.pathKey) == 1)
            val target = when {
                canonicalId in explicit -> canonicalId
                sourceId in explicit -> sourceId
                else -> null
            }
            if (target != null) {
                if (target in currentlyRated && metadata != null) anchors += metadata.copy(ratingId = target)
                shadowed++
            } else {
                val written = canonicalId ?: sourceId
                rating.setRating(written, note.ratingValue, nowMs)
                if (metadata != null) anchors += metadata.copy(ratingId = written)
                saved++
            }
        }
        db.rememberLiveRatedAmsTracks(anchors)
        if (!current()) throw AmsPromotionSourceExpired()
        AmsPreparedRatingPromotionResult(saved, shadowed)
    }
}

internal class AmsPromotionSourceExpired : IllegalStateException()
