package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Aggregate-only probe of actual search-derived candidates, not a dump index or recall test. */
class MusicBrainzShardLookupLiveTest {
    @Test fun exactLookupAndAudioTrackAcrossGenres() = runBlocking {
        assumeTrue(System.getenv("ARIA_MB_SHARD_LOOKUP_LIVE") == "1")
        val cap = ProviderCapability.CATALOG_SEARCH
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = listOf(ProviderDescriptor(mb,setOf(cap),ProviderReadiness.READY)),
            choices = mapOf(cap to listOf(ProviderChoice(mb,true,0))),
        ))
        val client = MusicBrainzClient(admission={gate})
        val search = MusicBrainzCatalogSearch(client,capability=cap)
        val adapter = MusicBrainzShardLookupAdapter(client)
        val corpus = listOf("indie pop","alternative rock","neo soul","jazz fusion",
            "death metal","baroque","dark ambient","trap","house","black metal","indie folk","post-punk")
        var acceptedTotal=0
        var attemptedTotal=0
        var invalidTotal=0
        for (tag in corpus) {
            val page=withTimeoutOrNull(25_000L) { search.searchRecordingsForTag(tag,50,0) }
            val hits=(page as? MusicBrainzCatalogSearchResult.Success<MusicBrainzRecordingHit>)?.page?.items.orEmpty()
            val candidates=rankMusicBrainzRecordingTagSample(tag,hits,2)
            var accepted=0
            var unavailable=0
            var rejected=0
            var changedVotes=0
            var invalid=0
            for (candidate in candidates) {
                val recording=UUID.fromString(candidate.musicBrainzId)
                val credits=candidate.artistCreditMbids.orEmpty().map(UUID::fromString)
                val result=withTimeoutOrNull(45_000L) { adapter.lookup(recording,tag) }
                delay(2_500L)
                attemptedTotal++
                when(result) {
                    null,MusicBrainzShardLookup.Unavailable -> unavailable++
                    is MusicBrainzShardLookup.Observed -> {
                        val p=result.proof
                        if (p.recordingMbid != recording) invalid++
                        val e=p.currentTag
                        if (p.orderedArtistMbids==credits && e!=null && e.tag==tag &&
                            e.netVotes>0 && p.isVideo==false && p.officialAudioRelease!=null &&
                            p.recordingMbid==recording) {
                            accepted++
                            if(e.netVotes!=candidate.recordingTagEvidence?.netVotes) changedVotes++
                        } else rejected++
                    }
                }
            }
            acceptedTotal+=accepted
            invalidTotal+=invalid
            val source=if(page is MusicBrainzCatalogSearchResult.Success<*>) "observed" else "unavailable"
            println("MB_SHARD_LOOKUP|tag=$tag|search=$source|candidates=${candidates.size}|accepted=$accepted|unavailable=$unavailable|rejected=$rejected|changed_votes=$changedVotes|invalid=$invalid")
        }
        println("MB_SHARD_LOOKUP_SUMMARY|attempted=$attemptedTotal|accepted=$acceptedTotal|invalid=$invalidTotal")
        assertTrue("No exact live proof; inspect aggregate report",acceptedTotal>0)
        assertTrue("Invalid identity or request budget",invalidTotal==0 && attemptedTotal<=24)
    }
}
