package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.discogs.CanonicalEditionEvidence
import com.music.aria.data.catalog.metadata.discogs.DiscogsEditionMatcher
import com.music.aria.data.catalog.metadata.discogs.DiscogsEditionVerdict
import com.music.aria.data.catalog.metadata.discogs.DiscogsKind
import com.music.aria.data.catalog.metadata.discogs.DiscogsRecord
import com.music.aria.data.catalog.metadata.discogs.DiscogsRelationResult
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
 * A direct MB Release -> Discogs Release relation, not a Master, cached
 * presentation verdict, search candidate, or globally unique Discogs track ID.
 * Initially support only explicit flat numbered audio CD or File editions.
 * The source slot key is a literal position within that exact native release.
 * Caller owns fresh native transport and the entire barcode candidate set.
 * Neither this session nor its preview authorizes queueing or publication.
 */
internal class A0DiscogsNativeEditionProof private constructor(
    private val lease: ProviderReadLease,
    private val revision: String,
    private val current: () -> Boolean,
) {
    private var revoked = false
    private var retained: A0ProviderEditionProof.Retained? = null
    private var observation: Observation? = null

    private data class Observation(
        val record: DiscogsRecord,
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

    /** A parser-produced flat audio-only observation; display filtering is
     * never sufficient. This does not claim a globally unique recording ID. */
    internal fun exactRecord(id: Long, record: DiscogsRecord): DiscogsRecord? {
        if (id !in 1..999_999_999_999L || record.link.kind != DiscogsKind.RELEASE ||
            record.link.id != id || record.unofficial || !safe(record.title) ||
            record.artistNames.isEmpty() || record.artistNames.any { !safe(it) }
        ) return null
        val native = record.nativeTracklist ?: return null
        val raw = record.acquisitionTrackObservation ?: return null
        if (record.nativeTracklistIncomplete || native.size !in 1..64 ||
            raw.rawRows != native.size || raw.explicitFlatTrackRows != native.size ||
            record.tracklist.size != native.size ||
            record.barcodes.size != 1 || !barcode.matches(record.barcodes.single())
        ) return null
        val formats = record.formats.map(::normalize)
        val family = formats.filter { it == "cd" || it == "file" }.distinct().singleOrNull()
            ?: return null
        if (formats.any { it !in supportedFormats } || formats.count { it == family } != 1)
            return null
        val positions = native.map { it.position ?: return null }
        if (positions.distinct().size != positions.size ||
            (!positions.all(flat::matches) && !positions.all(multi::matches))
        ) return null
        if (native.zip(record.tracklist).any { (slot, row) ->
                slot.position != row.first || slot.title != row.second ||
                    !safe(slot.title) || slot.workTitle != null ||
                    (slot.durationMs ?: 0L) !in 1L..86_400_000L ||
                    (slot.creditSpecified && !safe(slot.artistCredit))
            }
        ) return null
        return record.copy(
            nativeTracklist = native.toList(), tracklist = record.tracklist.toList(),
            artistNames = record.artistNames.toList(), artistIds = record.artistIds.toList(),
            labels = record.labels.toList(), barcodes = record.barcodes.toList(),
            formats = record.formats.toList(),
        )
    }

    @Synchronized
    fun project(
        id: Long,
        record: DiscogsRecord,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
        directReleaseRelation: DiscogsRelationResult,
    ): A0ProviderEditionProof.Preview? {
        if (!isCurrent()) return null
        val projected = try {
            val native = exactRecord(id, record)
            val mb = candidates.takeIf { candidateObservationComplete && it.size == 1 }?.singleOrNull()
            val linked = (directReleaseRelation as? DiscogsRelationResult.Linked)?.link
            if (native == null || mb == null || linked != native.link) null else match(native, mb)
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
            if (fresh != observation ||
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

    private fun match(record: DiscogsRecord, graph: MusicBrainzCatalogReleaseDetail):
        Pair<A0ProviderEditionProof.Preview, Observation>? {
        val release = canonicalId(graph.musicBrainzId) ?: return null
        val group = canonicalId(graph.groupMbid) ?: return null
        val native = record.nativeTracklist ?: return null
        if (!graph.status.equals("Official", true) || !graph.hasCompleteTracklist ||
            graph.isVideoOnlyContent == true || !graph.completeness.countsExplicitAndExact ||
            !graph.completeness.offsetsValid || !graph.completeness.positionsExplicitUnique ||
            graph.barcode != record.barcodes.single() || !safe(graph.title) || !safe(graph.artistDisplay) ||
            normalize(graph.title) != normalize(record.title) ||
            graph.artistCreditNames.map(::normalize) != record.artistNames.map(::normalize) ||
            graph.tracks.size != native.size
        ) return null
        val expectedFormat = if ("cd" in record.formats.map(::normalize)) "cd" else "digital media"
        if (graph.editionFormats.isEmpty() ||
            graph.editionFormats.any { normalize(it) != expectedFormat }
        ) return null
        val tracks = graph.tracks.sortedWith(compareBy({ it.mediumNumber }, { it.trackNumber }))
        val year = graph.releaseDate?.take(4)?.toIntOrNull() ?: return null
        if (year != record.year) return null
        // Reuse the existing independent edition verifier. Its relaxed title
        // or script comparisons do not replace the stricter exact slot test.
        val edition = CanonicalEditionEvidence(
            release, graph.title, graph.artistDisplay, graph.status, listOfNotNull(graph.barcode),
            tracks.map { it.title }, country = graph.country, releaseYear = year,
            creditedArtistNames = graph.artistCreditNames, musicBrainzReleaseGroupId = group,
            editionFormats = graph.editionFormats, editionLabelCatalogPairs = graph.editionLabelCatalogPairs,
            editionLabelCatalogComplete = graph.editionLabelCatalogComplete,
        )
        if (DiscogsEditionMatcher.assess(edition, record.link, record, explicitReleaseRelation = true)
            != DiscogsEditionVerdict.VERIFIED
        ) return null

        val sourceKey = "discogs:release:${record.link.id}"
        val sourceSlots = mutableListOf<A0ProviderEditionProof.SourceSlot>()
        val canonicalSlots = mutableListOf<A0ProviderEditionProof.CanonicalSlot>()
        for ((a, m) in native.zip(tracks)) {
            val position = a.position ?: return null
            val parts = position.split('-')
            val disc = if (parts.size == 1) 1 else parts[0].toInt()
            val track = parts.last().toInt()
            val nativeCredit = if (a.creditSpecified) a.artistCredit else record.artistNames.singleOrNull()
            val mbDuration = m.durationMs ?: return null
            val duration = a.durationMs ?: return null
            if (disc != m.mediumNumber || track != m.trackNumber ||
                normalize(a.title) != normalize(m.title) || !safe(nativeCredit) || !safe(m.artistDisplay) ||
                normalize(nativeCredit.orEmpty()) != normalize(m.artistDisplay.orEmpty()) ||
                mbDuration !in 1L..86_400_000L || abs(duration - mbDuration) > 2000L
            ) return null
            sourceSlots += A0ProviderEditionProof.SourceSlot("$sourceKey:position:$position", disc, track, a.title)
            canonicalSlots += A0ProviderEditionProof.CanonicalSlot(
                canonicalId(m.trackMbid) ?: return null, canonicalId(m.recordingMbid) ?: return null,
                disc, track,
                A0ProviderEditionProof.SlotFacts(m.title,m.artistDisplay,m.durationMs),
            )
        }
        val key = A0ProviderEditionProof.Key(A0ProviderEditionProof.Provider.DISCOGS, "release-position", sourceKey)
        val source = A0ProviderEditionProof.Source(key, revision, true, sourceSlots)
        val canonical = A0ProviderEditionProof.Canonical(release, group, canonicalSlots, graph.title)
        val proof = A0ProviderEditionProof.evaluate(source, canonical, A0ProviderEditionProof.Crosswalk(
            key, revision, release, group, sourceSlots.zip(canonicalSlots).map { (s,c) ->
                A0ProviderEditionProof.Claim(s.key, c, A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT)
            }
        )) ?: return null
        return proof to Observation(record, graph.copy(
            tracks = tracks, artistCreditNames = graph.artistCreditNames.toList(),
            editionFormats = graph.editionFormats.toList(), editionLabels = graph.editionLabels.toList(),
            editionLabelCatalogPairs = graph.editionLabelCatalogPairs.toList(),
            linkedAppleAlbumIds = graph.linkedAppleAlbumIds.toList(),
        ))
    }

    companion object {
        private val flat = Regex("^[1-9][0-9]{0,3}$")
        private val multi = Regex("^[1-9][0-9]{0,3}-[1-9][0-9]{0,3}$")
        private val barcode = Regex("^[0-9]{8,14}$")
        private val mbid = Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
        private val supportedFormats = setOf("cd", "file", "album", "single", "ep",
            "flac", "wav", "aiff", "alac", "mp3", "aac", "ogg vorbis", "reissue", "remastered")
        private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        private fun canonicalId(value: String?) = value?.trim()?.lowercase(Locale.ROOT)?.takeIf(mbid::matches)
        private fun safe(value: String?) = value != null && value.isNotBlank() && value.length <= 180 &&
            value == value.trim() && value.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

        fun open(gate: ProviderPolicyGate?, revision: String, current: () -> Boolean):
            A0DiscogsNativeEditionProof? {
            if (!safe(revision)) return null
            val lease = ProviderReadLease.acquire(gate, listOf(
                ProviderCapability.EDITION_METADATA to BuiltInProviderKeys.DISCOGS,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ,
            )) ?: return null
            return A0DiscogsNativeEditionProof(lease, revision, current).takeIf { it.isCurrent() }
        }
    }
}
