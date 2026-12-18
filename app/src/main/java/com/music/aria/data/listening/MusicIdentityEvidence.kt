package com.music.aria.data.listening

import com.music.aria.data.catalog.CanonicalCatalogDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Semantic identity is typed: the same literal ID in two namespaces is not a match. */
internal enum class MusicIdentityKind { ARTIST, RELEASE, RELEASE_GROUP }

internal data class MusicIdentityKey(val kind: MusicIdentityKind, val id: String) {
    init { require(id.isNotBlank()) }
}

/**
 * Observed identity relationships only, never acoustic similarity or a preference.
 * Empty relationships mean no verified edge in this snapshot, not a negative claim.
 * Unknown canonical recordings are omitted, rather than synthesized as identities.
 */
internal data class MusicIdentityEvidence(
    val recordingId: String,
    val artistIds: Set<String>,
    val releaseIds: Set<String>,
    val releaseGroupIds: Set<String>,
) {
    init {
        require(recordingId.isNotBlank())
        require((artistIds + releaseIds + releaseGroupIds).none { it.isBlank() })
    }

    fun keys(): Set<MusicIdentityKey> = buildSet {
        artistIds.forEach { add(MusicIdentityKey(MusicIdentityKind.ARTIST, it)) }
        releaseIds.forEach { add(MusicIdentityKey(MusicIdentityKind.RELEASE, it)) }
        releaseGroupIds.forEach { add(MusicIdentityKey(MusicIdentityKind.RELEASE_GROUP, it)) }
    }
}

internal fun interface MusicIdentityEvidenceReader {
    suspend fun read(recordingIds: List<String>): Map<String, MusicIdentityEvidence>
}

/**
 * Experimental Music Intelligence adapter over existing canonical catalog relations.
 * No title/name matching, no external requests, no provider-owned tags promoted to
 * recording-wide facts, and no new persistence. Eligibility is owned by Catalog,
 * not by this reader; callers supply the independently eligible RecordingIds.
 */
internal class RoomMusicIdentityEvidenceReader(
    private val catalog: CanonicalCatalogDatabase,
    private val chunkSize: Int = 500,
) : MusicIdentityEvidenceReader {
    init { require(chunkSize in 1..500) }

    override suspend fun read(recordingIds: List<String>): Map<String, MusicIdentityEvidence> {
        require(recordingIds.none { it.isBlank() })
        val result = linkedMapOf<String, MusicIdentityEvidence>()
        val dao = catalog.catalogDao()
        for (chunk in recordingIds.distinct().chunked(chunkSize)) {
            currentCoroutineContext().ensureActive()
            val rows = catalog.withTransaction {
                val existing = dao.recordingsByIds(chunk).mapTo(hashSetOf()) { it.id }
                val artists = dao.recordingArtistCreditIds(chunk).groupBy { it.recordingId }
                val releases = dao.recordingReleaseTitlesByIds(chunk).groupBy { it.recordingId }
                val groups = dao.recordingReleaseGroupLinksByIds(chunk).groupBy { it.recordingId }
                chunk.filter { it in existing }.associateWith { id ->
                    MusicIdentityEvidence(
                        recordingId = id,
                        artistIds = artists[id].orEmpty().mapTo(sortedSetOf()) { it.artistId },
                        releaseIds = releases[id].orEmpty().mapTo(sortedSetOf()) { it.releaseId },
                        releaseGroupIds = groups[id].orEmpty().mapTo(sortedSetOf()) { it.releaseGroupId },
                    )
                }
            }
            result.putAll(rows)
        }
        return result
    }
}

/** Per-channel overlap; no single manufactured similarity or double-counted aggregate. */
internal data class MusicIdentityOverlap(
    val sharedArtistIds: Set<String>,
    val sharedReleaseIds: Set<String>,
    val sharedReleaseGroupIds: Set<String>,
)

internal fun MusicIdentityEvidence.overlap(other: MusicIdentityEvidence): MusicIdentityOverlap =
    MusicIdentityOverlap(
        artistIds.intersect(other.artistIds),
        releaseIds.intersect(other.releaseIds),
        releaseGroupIds.intersect(other.releaseGroupIds),
    )
