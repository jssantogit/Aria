package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.AppleMusicBrainzEditionMatch
import com.music.aria.data.catalog.metadata.AppleMusicBrainzEditionMatcher
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesCatalogResult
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
    private var acceptedObservation: NativeObservation? = null

    private data class NativeObservation(
        val album: ItunesEditorialRelease,
        val candidates: Set<MusicBrainzCatalogReleaseDetail>,
        val verifiedReverseUpc: String?,
    )
    private data class Projection(
        val proof: A0ProviderEditionProof.Preview,
        val observation: NativeObservation,
    )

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

    internal val evidenceLease: ProviderReadLease get() = lease

    fun cancelJobOnRevoke(job: Job): () -> Unit = lease.cancelJobOnRevoke(job)

    /** Hold the exact native evidence and Soulseek DOWNLOAD tickets through one queue commit. */
    fun commitWith(downloadLease: ProviderReadLease, action: () -> Boolean): Boolean =
        lease.commitWith(downloadLease, action)

    /**
     * Produce proof using the actual native matcher, not an independently
     * supplied Verified DTO. The caller must supply its entire candidate
     * observation, including conflicting or uncertain candidates.
     */
    @Synchronized
    fun project(
        storefront: String,
        albumId: Long,
        lookup: ItunesCatalogResult,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
        // Only the existing IDM reverse-UPC verifier may supply this evidence.
        // It is not written into the original native source observation.
        verifiedReverseUpc: String? = null,
    ): A0ProviderEditionProof.Preview? {
        if (!isCurrent()) return null
        val projection = try {
            val album = exactAlbum(storefront, albumId, lookup)
            if (album == null) null else projectNative(album, candidates,
                candidateObservationComplete, verifiedReverseUpc)
        } catch (cancelled: CancellationException) {
            revoked = true
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (projection == null || !isCurrent()) {
            revoked = true
            return null
        }
        val proof = projection.proof
        val before = acceptedObservation
        if (before != null && before != projection.observation) {
            revoked = true
            return null
        }
        val previous = retained
        if (previous != null) {
            if (!previous.revalidate(proof.source, proof.canonical, proof.crosswalk, true)) {
                revoked = true
                return null
            }
        } else {
            retained = A0ProviderEditionProof.Retained(proof)
            acceptedObservation = projection.observation
        }
        return proof
    }

    /** Use the native raw-row observation, not an assembled display album
     * whose filtering/deduplication may have hidden contradictory rows.
     * Initially accept only complete audio-only responses; mixed media
     * requires a separate independently verified membership contract. */
    internal fun exactAlbum(storefront: String, albumId: Long,
        lookup: ItunesCatalogResult): ItunesEditorialRelease? {
        if (!Regex("^[a-z]{2}$").matches(storefront) || albumId <= 0L) return null
        val success = lookup as? ItunesCatalogResult.Success ?: return null
        val counts = success.albumLookupObservation ?: return null
        val rows = success.items.toList()
        if (success.possiblyTruncated || rows.size !in 2..65 ||
            counts.declaredResults != rows.size || counts.rawRows != rows.size ||
            counts.matchingSongRows != rows.size - 1 ||
            counts.matchingNonSongRows != 0 || counts.foreignSongRows != 0 ||
            counts.rejectedSongRows != 0 || counts.removedDuplicateOrDisputedSongs != 0 ||
            counts.verifiedMusicVideoRows != 0 || counts.verifiedBookletRows != 0 ||
            rows.map { it.scopedId }.distinct().size != rows.size ||
            rows.any { it.storefront != storefront ||
                when (it.type) {
                    ItunesCatalogItemType.ALBUM -> it.id != albumId
                    ItunesCatalogItemType.TRACK -> it.collectionId != albumId
                    else -> true
                }
            } ||
            rows.count { it.type == ItunesCatalogItemType.ALBUM } != 1
        ) return null
        return ItunesEditorialCatalog.assemble(storefront, rows).singleOrNull()
            ?.takeIf { it.appleCollectionId == albumId &&
                ItunesEditorialCatalog.hasExactAudioMembership(it) }
    }

    private fun projectNative(
        observedAlbum: ItunesEditorialRelease,
        observedCandidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
        verifiedReverseUpc: String?,
    ): Projection? {
        if (!candidateObservationComplete || observedCandidates.size !in 1..128 ||
            observedCandidates.sumOf { it.tracks.size.toLong() } > 4096L ||
            observedAlbum.tracks.size !in 1..64
        ) return null
        // Freeze the lists used by both the matcher and the projection.
        val album = observedAlbum.copy(
            tracks = observedAlbum.tracks.sortedWith(compareBy({ it.discNumber }, { it.trackNumber })),
            artworkUrl = null,
            musicBrainzRecordingIds = observedAlbum.musicBrainzRecordingIds.toMap(),
        )
        val candidates = observedCandidates.map { candidate ->
            if (candidate.tracks.size > 500) return null
            candidate.copy(
                tracks = candidate.tracks.sortedWith(compareBy({ it.mediumNumber }, { it.trackNumber })),
                artistCreditNames = candidate.artistCreditNames.toList(),
                editionLabels = candidate.editionLabels.toList(),
                editionFormats = candidate.editionFormats.toList(),
                editionLabelCatalogPairs = candidate.editionLabelCatalogPairs.toList(),
                linkedAppleAlbumIds = candidate.linkedAppleAlbumIds.toList(),
            )
        }
        if (!ItunesEditorialCatalog.hasExactAudioMembership(album)) return null
        if (verifiedReverseUpc != null && (album.upc != null ||
                !Regex("^[0-9]{8,14}$").matches(verifiedReverseUpc))
        ) return null
        val matchingAlbum = if (verifiedReverseUpc != null) album.copy(upc = verifiedReverseUpc) else album
        val verified = AppleMusicBrainzEditionMatcher.matchWithExplicitAlbumLinks(matchingAlbum, candidates)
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
                    A0ProviderEditionProof.SlotFacts(it.title,it.artistDisplay,it.durationMs),
                )
            },
            releaseTitle = mb.title,
        )
        val proof = A0ProviderEditionProof.fromItunesVerified(
            source, canonical, A0ProviderEditionProof.ItunesVerifiedEdition(
                verified.appleScopedId, verified.musicBrainzReleaseId,
                verified.musicBrainzReleaseGroupId,
                verified.recordingLinks.map {
                    A0ProviderEditionProof.ItunesVerifiedLink(it.appleScopedId, it.musicBrainzRecordingId)
                },
            ),
        ) ?: return null
        return Projection(proof, NativeObservation(album, candidates.toSet(), verifiedReverseUpc))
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
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            )) ?: return null
            return A0ItunesNativeEditionProof(lease, revision, observationCurrent)
                .takeIf { it.isCurrent() }
        }
    }
}
