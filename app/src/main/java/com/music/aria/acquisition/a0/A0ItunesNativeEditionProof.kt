package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.AppleMusicBrainzEditionMatch
import com.music.aria.data.catalog.metadata.AppleMusicBrainzEditionMatcher
import com.music.aria.data.catalog.metadata.ItunesEditorialCatalog
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.util.Locale

/**
 * Read-only bridge for the real IDM iTunes and MusicBrainz model types.
 * Open a session BEFORE fetching either source. The caller owns observation
 * generation, complete candidate discovery and source transport; this bridge
 * does not make provider requests or grant download/publication authority.
 */
internal class A0ItunesNativeEditionProof private constructor(
    private val lease: ProviderReadLease,
    private val revision: String,
    private val observationCurrent: () -> Boolean,
) {
    private var revoked = false
    private var retained: A0ProviderEditionProof.Retained? = null

    @Synchronized
    fun isCurrent(): Boolean {
        if (revoked) return false
        val current = try {
            lease.isCurrent() && observationCurrent() && lease.isCurrent()
        } catch (cancelled: CancellationException) {
            revoked = true
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!current) revoked = true
        return current
    }

    fun cancelJobOnRevoke(job: Job): () -> Unit = lease.cancelJobOnRevoke(job)

    /**
     * Produce proof using the actual native matcher, not an independently
     * supplied Verified DTO. The caller must supply its entire candidate
     * observation, including conflicting or uncertain candidates.
     */
    @Synchronized
    fun project(
        album: ItunesEditorialRelease,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
    ): A0ProviderEditionProof.Preview? {
        if (!isCurrent()) return null
        val proof = projectNative(album, candidates, candidateObservationComplete)
        if (proof == null) {
            revoked = true
            return null
        }
        if (!isCurrent()) return null
        val previous = retained
        if (previous != null) {
            if (!previous.revalidate(proof.source, proof.canonical, proof.crosswalk, true)) {
                revoked = true
                return null
            }
        } else {
            retained = A0ProviderEditionProof.Retained(proof)
        }
        return proof
    }

    private fun projectNative(
        observedAlbum: ItunesEditorialRelease,
        observedCandidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
    ): A0ProviderEditionProof.Preview? {
        if (!candidateObservationComplete || observedCandidates.size !in 1..128 ||
            observedAlbum.tracks.size !in 1..64
        ) return null
        // Freeze the lists used by both the matcher and the projection.
        val album = observedAlbum.copy(
            tracks = observedAlbum.tracks.toList(),
            musicBrainzRecordingIds = observedAlbum.musicBrainzRecordingIds.toMap(),
        )
        val candidates = observedCandidates.map { candidate ->
            if (candidate.tracks.size > 500) return null
            candidate.copy(
                tracks = candidate.tracks.toList(),
                artistCreditNames = candidate.artistCreditNames.toList(),
                editionLabels = candidate.editionLabels.toList(),
                editionFormats = candidate.editionFormats.toList(),
                editionLabelCatalogPairs = candidate.editionLabelCatalogPairs.toList(),
                linkedAppleAlbumIds = candidate.linkedAppleAlbumIds.toList(),
            )
        }
        if (!ItunesEditorialCatalog.hasExactAudioMembership(album)) return null
        val verified = AppleMusicBrainzEditionMatcher.matchWithExplicitAlbumLinks(album, candidates)
            as? AppleMusicBrainzEditionMatch.Verified ?: return null
        val mb = candidates.filter {
            it.musicBrainzId.trim().lowercase(Locale.ROOT) == verified.musicBrainzReleaseId
        }.distinct().singleOrNull() ?: return null
        if (!mb.hasCompleteTracklist || !mb.completeness.countsExplicitAndExact ||
            !mb.completeness.offsetsValid || !mb.completeness.positionsExplicitUnique ||
            mb.tracks.size != album.tracks.size ||
            album.musicBrainzReleaseId?.let {
                it.trim().lowercase(Locale.ROOT) != verified.musicBrainzReleaseId
            } == true
        ) return null
        val ordered = album.tracks.sortedWith(compareBy({ it.discNumber }, { it.trackNumber }))
        val source = A0ProviderEditionProof.Source(
            key = A0ProviderEditionProof.Key(
                A0ProviderEditionProof.Provider.ITUNES, album.storefront, album.appleScopedId,
            ),
            revision = revision,
            complete = true,
            slots = ordered.map {
                A0ProviderEditionProof.SourceSlot(
                    it.scopedId, it.discNumber ?: return null, it.trackNumber ?: return null, it.title,
                )
            },
        )
        val canonical = A0ProviderEditionProof.Canonical(
            releaseMbid = verified.musicBrainzReleaseId,
            groupMbid = verified.musicBrainzReleaseGroupId,
            slots = mb.tracks.sortedWith(compareBy({ it.mediumNumber }, { it.trackNumber })).map {
                A0ProviderEditionProof.CanonicalSlot(
                    it.trackMbid.trim().lowercase(Locale.ROOT),
                    it.recordingMbid.trim().lowercase(Locale.ROOT),
                    it.mediumNumber, it.trackNumber,
                )
            },
        )
        return A0ProviderEditionProof.fromItunesVerified(
            source, canonical, A0ProviderEditionProof.ItunesVerifiedEdition(
                verified.appleScopedId, verified.musicBrainzReleaseId,
                verified.musicBrainzReleaseGroupId,
                verified.recordingLinks.map {
                    A0ProviderEditionProof.ItunesVerifiedLink(it.appleScopedId, it.musicBrainzRecordingId)
                },
            ),
        )
    }

    companion object {
        fun open(
            gate: ProviderPolicyGate?,
            revision: String,
            observationCurrent: () -> Boolean,
        ): A0ItunesNativeEditionProof? {
            if (revision.isBlank() || revision.length > 180 || revision != revision.trim() ||
                revision.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            ) return null
            val lease = ProviderReadLease.acquire(gate, listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            )) ?: return null
            return A0ItunesNativeEditionProof(lease, revision, observationCurrent)
                .takeIf { it.isCurrent() }
        }
    }
}
