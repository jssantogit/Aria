package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Independent Apple Music native album proof; never reinterpret its resource IDs
 * as iTunes IDs. The first supported evidence path is a native album UPC plus
 * a complete barcode-index observation of MusicBrainz release graphs. No
 * inferred UPC, release-group-only match, title-only join or playback authority.
 */
internal class A0AppleMusicNativeEditionProof private constructor(
    private val lease: ProviderReadLease,
    private val revision: String,
    private val current: () -> Boolean,
) {
    private var revoked = false
    private var retained: A0ProviderEditionProof.Retained? = null
    private var observation: Observation? = null

    private data class Observation(
        val album: AppleMusicWebAlbum,
        val canonical: MusicBrainzCatalogReleaseDetail,
    )

    @Synchronized
    fun isCurrent(): Boolean {
        if (revoked) return false
        val valid = try {
            lease.isCurrent() && current() && lease.isCurrent()
        } catch (cancelled: CancellationException) {
            revoked = true
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!valid) revoked = true
        return valid
    }

    internal val evidenceLease: ProviderReadLease get() = lease

    fun cancelJobOnRevoke(job: Job): () -> Unit = lease.cancelJobOnRevoke(job)

    /** Hold the exact native evidence and Soulseek DOWNLOAD tickets through one queue commit. */
    fun commitWith(downloadLease: ProviderReadLease, action: () -> Boolean): Boolean =
        lease.commitWith(downloadLease, action)

    /** Only raw, terminal, audio-only membership may enter barcode discovery. */
    internal fun exactAlbum(
        storefront: String,
        albumId: String,
        outcome: AppleMusicWebOutcome<AppleMusicWebAlbum>,
    ): AppleMusicWebAlbum? {
        if (!market.matches(storefront) || !nativeId.matches(albumId)) return null
        val album = (outcome as? AppleMusicWebOutcome.Complete)?.value ?: return null
        val identity = album.identity
        val rows = album.tracks.toList()
        val count = identity.trackCount ?: return null
        val raw = album.nativeTrackObservation ?: return null
        if (identity.kind != AppleMusicWebKind.ALBUM || identity.id != albumId ||
            identity.storefront != storefront || !safeText(identity.title) ||
            !safeText(identity.artistName) || !barcode.matches(identity.upc.orEmpty()) ||
            album.possiblyTruncated || count !in 1..64 ||
            rows.size != count || raw.declaredTracks != count ||
            raw.rawRows != count || raw.convertedRows != count || !raw.terminal ||
            rows.map { it.scopedId }.distinct().size != count ||
            rows.map { it.discNumber to it.trackNumber }.distinct().size != count ||
            rows.any { row ->
                row.kind != AppleMusicWebKind.SONG || row.storefront != storefront ||
                    !nativeId.matches(row.id) || row.albumId?.let { it != albumId } == true ||
                    !safeText(row.title) || !safeText(row.artistName) ||
                    (row.discNumber ?: 0) <= 0 || (row.trackNumber ?: 0) <= 0 ||
                    (row.durationMillis ?: 0L) !in 1L..86_400_000L
            }
        ) return null
        // Only evidence-bearing fields participate in retained equality.
        fun freeze(item: com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem) =
            item.copy(artworkUrl = null, previewUrl = null, editorialTallHeroUrl = null,
                editorialMotionUrl = null, editorialMotionFallbackUrl = null,
                genreNames = emptyList())
        return album.copy(
            identity = freeze(identity),
            tracks = rows.sortedWith(compareBy({ it.discNumber }, { it.trackNumber })).map(::freeze),
            artists = emptyList(),
        )
    }

    /**
     * Evaluate all completely observed barcode candidates before rejecting.
     * A unique full slot match is sufficient; multiple matching editions
     * require an unambiguous direct native album URL relation. Incomplete
     * graphs or competing direct links are not negative evidence.
     */
    @Synchronized
    fun project(
        storefront: String,
        albumId: String,
        outcome: AppleMusicWebOutcome<AppleMusicWebAlbum>,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
    ): A0ProviderEditionProof.Preview? {
        if (!isCurrent()) return null
        val projected = try {
            val album = exactAlbum(storefront, albumId, outcome)
            if (album == null || !candidateObservationComplete ||
                candidates.size !in 1..12 ||
                candidates.map { it.musicBrainzId }.distinct().size != candidates.size ||
                candidates.any { !completeCandidate(it,album) }) null
            else {
                val matching = candidates.mapNotNull { match(album,it) }
                val linked = candidates.filter { albumId.toLong() in it.linkedAppleAlbumIds }
                // A direct link to a graph that fails full slot validation is
                // conflicting evidence, not permission to use a different one.
                if(linked.size>1) null
                else if(linked.size==1) matching.singleOrNull {
                    it.second.canonical.musicBrainzId==linked.single().musicBrainzId
                }
                else matching.singleOrNull()
            }
        } catch (cancelled: CancellationException) {
            revoked = true
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (projected == null || !isCurrent()) {
            revoked = true
            return null
        }
        val (proof, fresh) = projected
        val previous = retained
        if (previous != null) {
            if (observation != fresh ||
                !previous.revalidate(proof.source, proof.canonical, proof.crosswalk, true)
            ) {
                revoked = true
                return null
            }
        } else {
            retained = A0ProviderEditionProof.Retained(proof)
            observation = fresh
        }
        return proof
    }

    private fun completeCandidate(graph:MusicBrainzCatalogReleaseDetail,
        album:AppleMusicWebAlbum):Boolean =
        canonicalMbid(graph.musicBrainzId)!=null &&
            canonicalMbid(graph.groupMbid)!=null &&
            graph.barcode==album.identity.upc &&
            graph.hasCompleteTracklist && graph.completeness.countsExplicitAndExact &&
            graph.completeness.offsetsValid && graph.completeness.positionsExplicitUnique &&
            graph.tracks.isNotEmpty() && graph.tracks.all {
                canonicalMbid(it.trackMbid)!=null && canonicalMbid(it.recordingMbid)!=null &&
                    safeText(it.title) && safeText(it.artistDisplay) &&
                    (it.durationMs ?:0L)>0L
            }

    private fun match(
        album: AppleMusicWebAlbum,
        graph: MusicBrainzCatalogReleaseDetail,
    ): Pair<A0ProviderEditionProof.Preview, Observation>? {
        val identity = album.identity
        val release = canonicalMbid(graph.musicBrainzId) ?: return null
        val group = canonicalMbid(graph.groupMbid) ?: return null
        if (!graph.status.equals("Official", ignoreCase = true) ||
            graph.isVideoOnlyContent == true || !graph.hasCompleteTracklist ||
            !graph.completeness.countsExplicitAndExact || !graph.completeness.offsetsValid ||
            !graph.completeness.positionsExplicitUnique || graph.barcode != identity.upc ||
            !safeText(graph.title) || !safeText(graph.artistDisplay) ||
            graph.artistCreditNames.isEmpty() ||
            normalize(identity.title.replace(suffix, "")) != normalize(graph.title) ||
            normalize(identity.artistName.orEmpty()) != normalize(graph.artistDisplay.orEmpty()) ||
            graph.tracks.size != album.tracks.size
        ) return null
        val appleYear = identity.releaseDate?.take(4)?.toIntOrNull()
        val mbYear = graph.releaseDate?.take(4)?.toIntOrNull()
        if (appleYear != null && mbYear != null && appleYear != mbYear) return null
        val tracks = graph.tracks.sortedWith(compareBy({ it.mediumNumber }, { it.trackNumber }))
        val slots = album.tracks.zip(tracks).map { (a, m) ->
            val track = canonicalMbid(m.trackMbid) ?: return null
            val recording = canonicalMbid(m.recordingMbid) ?: return null
            val duration = m.durationMs ?: return null
            val nativeDuration = a.durationMillis ?: return null
            if (m.mediumNumber != a.discNumber || m.trackNumber != a.trackNumber ||
                normalize(a.title) != normalize(m.title) ||
                !safeText(m.artistDisplay) ||
                normalize(a.artistName.orEmpty()) != normalize(m.artistDisplay.orEmpty()) ||
                duration !in 1L..86_400_000L || abs(nativeDuration - duration) > 2000L
            ) return null
            A0ProviderEditionProof.CanonicalSlot(track, recording, m.mediumNumber, m.trackNumber,
                A0ProviderEditionProof.SlotFacts(m.title,m.artistDisplay,m.durationMs))
        }
        val key = A0ProviderEditionProof.Key(A0ProviderEditionProof.Provider.APPLE_MUSIC,
            identity.storefront, identity.scopedId)
        val source = A0ProviderEditionProof.Source(key, revision, true, album.tracks.map {
            A0ProviderEditionProof.SourceSlot(it.scopedId, checkNotNull(it.discNumber),
                checkNotNull(it.trackNumber), it.title)
        })
        val canonical = A0ProviderEditionProof.Canonical(release, group, slots, graph.title)
        val crosswalk = A0ProviderEditionProof.Crosswalk(key, revision, release, group,
            source.slots.zip(slots).map { (a, c) ->
                A0ProviderEditionProof.Claim(a.key, c,
                    A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT)
            })
        val proof = A0ProviderEditionProof.evaluate(source, canonical, crosswalk) ?: return null
        val frozen = graph.copy(
            tracks = tracks, artistCreditNames = graph.artistCreditNames.toList(),
            editionLabels = graph.editionLabels.toList(), editionFormats = graph.editionFormats.toList(),
            editionLabelCatalogPairs = graph.editionLabelCatalogPairs.toList(),
            linkedAppleAlbumIds = graph.linkedAppleAlbumIds.toList(),
        )
        return proof to Observation(album, frozen)
    }

    companion object {
        private val market = Regex("^[a-z]{2}$")
        private val nativeId = Regex("^[1-9][0-9]{0,11}$")
        private val barcode = Regex("^[0-9]{8,14}$")
        private val mbid = Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
        private val suffix = Regex("""\s(?:[-–—]\s(?:EP|Single)|\((?:EP|Single)\)|\[(?:EP|Single)\])$""",
            RegexOption.IGNORE_CASE)
        private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        private fun canonicalMbid(value: String?) =
            value?.trim()?.lowercase(Locale.ROOT)?.takeIf(mbid::matches)
        private fun safeText(value: String?) = value != null && value.isNotBlank() &&
            value.length <= 180 && value == value.trim() &&
            value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

        fun open(gate: ProviderPolicyGate?, revision: String,
            current: () -> Boolean): A0AppleMusicNativeEditionProof? {
            if (!safeText(revision)) return null
            val lease = ProviderReadLease.acquire(gate, listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            )) ?: return null
            return A0AppleMusicNativeEditionProof(lease, revision, current).takeIf { it.isCurrent() }
        }
    }
}
