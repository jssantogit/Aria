package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reuse successful exact edition reconciliation performed by album detail.
 * No network access, no title-based search, no persistence of new claims.
 * Original read grants remain required; an expired or revoked proof cannot
 * become a new genre ranking candidate. */
internal class ItunesGenreVerifiedRecordingMemo(
    private val nowMillis: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private data class Entry(
        val album: ItunesEditorialRelease,
        val links: List<ItunesVerifiedRecordingLink>,
        val isCurrent: () -> Boolean,
        val at: Long,
    )

    private val entries = linkedMapOf<String, Entry>()
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    private fun valid(entry: Entry): Boolean =
        entry.isCurrent() && nowMillis() - entry.at in 0L until 6L * 60 * 60 * 1000

    @Synchronized
    fun purgeRevoked() {
        if (entries.entries.removeAll { !valid(it.value) }) _revision.value++
    }

    @Synchronized
    fun record(
        album: ItunesEditorialRelease,
        evidence: AppleTriSourceEditorialEntry,
        isCurrent: () -> Boolean,
    ) {
        val match = evidence.match as? AppleMusicBrainzEditionMatch.Verified ?: return
        if (!isCurrent() || match.appleScopedId != album.appleScopedId ||
            evidence.release.appleScopedId != album.appleScopedId ||
            evidence.release.tracks != album.tracks ||
            evidence.release.artistId != album.artistId ||
            evidence.release.title != album.title ||
            evidence.release.genre != album.genre ||
            album.trackCount == null || album.trackCount != album.tracks.size ||
            match.recordingLinks.map { it.appleScopedId }.toSet() != album.tracks.map { it.scopedId }.toSet() ||
            match.recordingLinks.size != album.tracks.size ||
            evidence.release.musicBrainzRecordingIds != match.recordingLinks.associate {
                it.appleScopedId to it.musicBrainzRecordingId
            }) return
        purgeRevoked()
        val existing = entries[album.appleScopedId]
        // A conflicting fresh reconciliation withdraws both observations.
        if (existing != null && existing.links.toSet() != match.recordingLinks.toSet()) {
            entries.remove(album.appleScopedId)
            _revision.value++
            return
        }
        entries.remove(album.appleScopedId)
        entries[album.appleScopedId] = Entry(album, match.recordingLinks.toList(), isCurrent, nowMillis())
        while (entries.size > 64) entries.remove(entries.keys.first())
        _revision.value++
    }

    /** Identity-only view for an independently admitted AMS song set.
     * Does not export iTunes editorial membership or grant playback. */
    @Synchronized
    fun verifiedTracksFor(storefront: String, albumIds: Set<String>): List<NativeGenreRecordingEvidence> {
        if (!storefront.matches(Regex("[a-z]{2}")) || albumIds.isEmpty()) return emptyList()
        return entries.values.filter { entry ->
            valid(entry) && entry.album.storefront == storefront &&
                entry.album.appleScopedId in albumIds
        }.flatMap { entry ->
            val links = entry.links.associate { it.appleScopedId to it.musicBrainzRecordingId }
            entry.album.tracks.mapNotNull { track ->
                val mbid = links[track.scopedId] ?: return@mapNotNull null
                if (track.type != ItunesCatalogItemType.TRACK ||
                    track.storefront != storefront || track.collectionId != entry.album.appleCollectionId ||
                    track.title.isBlank() || track.artistName.isNullOrBlank()) return@mapNotNull null
                NativeGenreRecordingEvidence(
                    com.music.aria.data.providers.BuiltInProviderKeys.ITUNES,
                    track.scopedId, mbid, track.title, track.artistName.orEmpty(), entry.album.appleScopedId,
                )
            }
        }.groupBy { it.nativeTrackId }.values.mapNotNull { it.distinct().singleOrNull() }
    }

    /** Current genre releases establish membership independently. Album detail
     * supplies the exact track list and its already reconciled recording IDs.
     * Missing/changed edition identity is not a reason to do an extra lookup. */
    @Synchronized
    fun evidenceFor(
        tag: String,
        storefront: String,
        currentReleases: List<ItunesEditorialRelease>,
    ): List<NativeGenreRecordingEvidence> {
        val joined = currentReleases.groupBy { it.appleScopedId }.values.mapNotNull { rows ->
            val current = rows.first()
            if (rows.any { it.storefront != storefront ||
                    it.appleCollectionId != current.appleCollectionId ||
                    it.artistId != current.artistId ||
                    it.artistName != current.artistName || it.title != current.title ||
                    !AppleExploreGenrePolicy.matches(tag, it.genre) } ||
                rows.mapNotNull { it.upc }.distinct().size > 1) return@mapNotNull null
            val memo = entries[current.appleScopedId]?.takeIf(::valid) ?: return@mapNotNull null
            val detail = memo.album
            if (detail.storefront != storefront ||
                detail.appleCollectionId != current.appleCollectionId ||
                detail.artistId != current.artistId || detail.artistName != current.artistName ||
                detail.title != current.title ||
                (detail.upc != null && rows.any { it.upc != null && it.upc != detail.upc }) ||
                rows.any { it.trackCount != null && it.trackCount != detail.trackCount } ||
                !AppleExploreGenrePolicy.matches(tag, detail.genre)) return@mapNotNull null
            // A landing can omit tracks, but any observations it does
            // supply must agree with the reconciled edition. Never let a
            // cached tracklist override a newer contradictory native claim.
            val detailTracks = detail.tracks.associateBy { it.scopedId }
            val verifiedIds = memo.links.associate {
                it.appleScopedId to it.musicBrainzRecordingId
            }
            if (rows.any { row ->
                    row.tracks.any { observed ->
                        val verified = detailTracks[observed.scopedId]
                        verified == null || observed.type != verified.type ||
                            observed.collectionId != verified.collectionId ||
                            observed.storefront != verified.storefront ||
                            observed.title != verified.title ||
                            observed.artistId != verified.artistId ||
                            observed.artistName != verified.artistName ||
                            (observed.discNumber != null && verified.discNumber != null &&
                                observed.discNumber != verified.discNumber) ||
                            (observed.trackNumber != null && verified.trackNumber != null &&
                                observed.trackNumber != verified.trackNumber)
                    } || row.musicBrainzRecordingIds.any { (id, mbid) ->
                        verifiedIds[id] != mbid
                    }
                }) return@mapNotNull null
            detail.copy(musicBrainzRecordingIds = emptyMap()) to memo.links
        }
        return itunesGenreRecordingEvidence(tag, storefront, joined.map { it.first },
            joined.flatMap { it.second })
    }
}
