package com.music.aria.acquisition.a0

import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogIndex
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Optional explicit-request metadata import. Only an independently verified
 * native edition may populate a missing canonical Release. A conflicting or
 * incomplete existing Release must be refreshed by its normal catalog owner,
 * never repaired just to pass acquisition.
 *
 * No peer data, provider-to-MB identity claims, local MediaAssets, queue,
 * transfer or publication. Existing index owns all MusicBrainz persistence.
 */
internal class A0VerifiedEditionCacheHydrator(
    private val database:CanonicalCatalogDatabase,
) {
    private val dao=database.catalogDao()
    private val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
    private val index=MusicBrainzCatalogIndex(database)

    private class Abort:RuntimeException()

    suspend fun prepare(
        proof:A0ProviderEditionProof.Preview,
        graph:MusicBrainzCatalogReleaseDetail,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        current:()->Boolean,
    ):A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch? = try {
        val frozen=graph.copy(
            tracks=graph.tracks.sortedWith(compareBy({it.mediumNumber},{it.trackNumber})),
            artistCreditNames=graph.artistCreditNames.toList(),
            editionLabels=graph.editionLabels.toList(),
            editionFormats=graph.editionFormats.toList(),
            editionLabelCatalogPairs=graph.editionLabelCatalogPairs.toList(),
            linkedAppleAlbumIds=graph.linkedAppleAlbumIds.toList(),
        )
        if(!matchesGraph(proof.canonical,frozen) || !current())null
        else database.withTransaction {
            if(!current())throw Abort()
            val release=proof.canonical.releaseMbid
            if(dao.entityIdForExternalIdentity("musicbrainz","release",release)!=null) {
                // Existing edition: read only, including a cache miss.
                return@withTransaction reader.prepareProviderEditionBatch(proof,quality,current)
            }
            // Never move an existing Track into a new edition. The outer
            // transaction also rules out a concurrent destructive index update.
            if(proof.canonical.slots.any { dao.catalogMusicBrainzTrack(it.trackMbid)!=null })
                throw Abort()
            // No existing Release snapshot -> index's destructive XML lookup
            // is unreachable. Nested Room operations join this transaction.
            index.persistReleaseDetail(frozen) ?:throw Abort()
            if(!current())throw Abort()
            val prepared=reader.prepareProviderEditionBatch(proof,quality,current)
                ?:throw Abort()
            if(!current())throw Abort()
            prepared
        }
    }catch(cancelled:CancellationException) {
        throw cancelled
    }catch(_:Exception) {
        null
    }

    /** Exact MusicBrainz source, no independent vendor/UPC proof needed.
     * A complete direct graph may fill an absent cache; never rewrite an
     * existing contradictory release as a side effect of a download tap. */
    suspend fun prepareDirectMusicBrainz(
        graph:MusicBrainzCatalogReleaseDetail,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        current:()->Boolean,
    ):List<A0MusicBrainzAcquisitionCatalogReader.PreparedTrack>? = try {
        if(!A0MusicBrainzAcquisitionCatalogReader.directEditionComplete(graph) || !current())null
        else database.withTransaction {
            if(!current())throw Abort()
            if(dao.entityIdForExternalIdentity("musicbrainz","release",graph.musicBrainzId)!=null)
                return@withTransaction reader.prepareDirectEdition(graph,quality).takeIf { current() }
            if(graph.tracks.any { dao.catalogMusicBrainzTrack(checkNotNull(it.trackMbid))!=null })
                throw Abort()
            index.persistReleaseDetail(graph) ?:throw Abort()
            val prepared=reader.prepareDirectEdition(graph,quality) ?:throw Abort()
            if(!current())throw Abort()
            prepared
        }
    } catch(cancelled:CancellationException) { throw cancelled }
    catch(_:Exception) { null }

    private fun matchesGraph(canonical:A0ProviderEditionProof.Canonical,
        graph:MusicBrainzCatalogReleaseDetail):Boolean {
        fun normalized(value:String?)=value?.trim()?.lowercase(Locale.ROOT)
        if(canonical.releaseTitle==null ||
            canonical.releaseMbid!=normalized(graph.musicBrainzId) ||
            canonical.groupMbid!=normalized(graph.groupMbid) ||
            canonical.releaseTitle!=graph.title ||
            !graph.status.equals("Official",true) || graph.isVideoOnlyContent==true ||
            !graph.hasCompleteTracklist || !graph.completeness.countsExplicitAndExact ||
            !graph.completeness.offsetsValid || !graph.completeness.positionsExplicitUnique ||
            canonical.slots.size!=graph.tracks.size ||
            canonical.slots.size !in 1..64)return false
        return canonical.slots.zip(graph.tracks).all { (slot,track) ->
            val facts=slot.facts
            facts!=null && !facts.artistCredit.isNullOrBlank() &&
                (facts.durationMs ?:0L) in 15_000L..7_200_000L &&
                slot.trackMbid==normalized(track.trackMbid) &&
                slot.recordingMbid==normalized(track.recordingMbid) &&
                slot.disc==track.mediumNumber && slot.track==track.trackNumber &&
                facts.title==track.title && facts.artistCredit==track.artistDisplay &&
                facts.durationMs==track.durationMs
        }
    }
}
