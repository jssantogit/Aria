package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.data.settings.DownloadQualityProfile
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class A0ManualReviewCandidatePolicyTest {
    private val profile=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.HIGH_QUALITY)
    private val target=SoulseekBatchPlan.Entry(
        "magnetic","ILLIT - Magnetic","SUPER REAL ME",161)

    private fun offer(peer:String,track:String,bitrate:Int?=320,seconds:Int=161,
        folderAlbum:String="SUPER REAL ME"):A0ObservedCandidateHandoff.Choice {
        val handoff=A0ObservedCandidateHandoff(
            Socket(),"local",177,true,
            searchPhrase=target.query,requestedAlbum=target.album,
            expectedDurationSeconds=161,qualityProfile=profile,
            collectReleaseShadow=true)
        val file=A0SoulseekSearchFile(
            "Music\\ILLIT\\$folderAlbum\\ILLIT - $track.mp3",
            seconds.toLong()*40_000,"mp3",if(bitrate!=null)
                mapOf(0 to bitrate,1 to seconds) else mapOf(1 to seconds))
        handoff.offerParsed(A0SoulseekSearchResponse(
            peer,177,listOf(file),emptyList(),true,128_000,0),peer)
        return handoff.releaseShadowChoices().single()
    }

    private fun exactReleaseTarget():SoulseekBatchPlan.Entry {
        val intent=A0CanonicalAcquisitionIntent.confirmedCatalog(
            title="Magnetic",
            ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                recordingMbid="11111111-1111-4111-8111-111111111111",
                releaseMbid="22222222-2222-4222-8222-222222222222",
                releaseGroupMbid="33333333-3333-4333-8333-333333333333",
            ),
            artistCredits=listOf("ILLIT"),
            requestedAlbum="SUPER REAL ME",
            strictExactRelease=true,
            expectedDurationSeconds=161,
            quality=profile,
        )
        val prepared=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            trackMbid="44444444-4444-4444-8444-444444444444",
            query=target.query,
            intent=intent,
            catalogRecordingId="recording-entity",
            scope=A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION,
            mediumNumber=1,
            trackNumber=1,
        )
        return checkNotNull(SoulseekBatchPlan.fromPrepared(prepared))
    }

    @Test fun efficientCodecCandidatesRemainManuallySelectableWhenQualityMatches() {
        for((extension,rate) in listOf("opus" to 160,"ogg" to 192)) {
            val handoff=A0ObservedCandidateHandoff(
                Socket(),"local",177,true,searchPhrase=target.query,
                requestedAlbum=target.album,expectedDurationSeconds=161,
                qualityProfile=profile,collectReleaseShadow=true)
            val file=A0SoulseekSearchFile(
                "Music\\ILLIT\\SUPER REAL ME\\ILLIT - Magnetic.$extension",
                161L*rate*125L,extension,mapOf(0 to rate,1 to 161))
            assertTrue(handoff.offerParsed(A0SoulseekSearchResponse(
                "peer-$extension",177,listOf(file),emptyList(),true,128_000,0),
                "peer-$extension"))
            val candidate=handoff.releaseShadowChoices().single()
            assertEquals(listOf(candidate),
                A0ManualReviewCandidatePolicy.retain(target,listOf(candidate),profile))
        }
    }

    @Test fun ambiguousGoodOffersRetainedForHumanInsteadOfAnotherSearch() {
        val all=listOf(offer("a","Magnetic"),offer("b","Magnetic"))
        val found=A0ManualReviewCandidatePolicy.retain(target,all,profile)
        assertEquals(2,found.size)
        assertTrue(found.containsAll(all))
    }

    @Test fun wrongSongAndBelowRequestedQualityNeverEnterReviewTransferPicker() {
        val list=listOf(offer("good","Magnetic"),
            offer("wrong","Other Track"),offer("low","Magnetic",128))
        val result=A0ManualReviewCandidatePolicy.retain(target,list,profile)
        assertEquals(listOf(list[0]),result)
    }

    @Test fun missingAdvertisedBitrateRemainsHumanReviewableButNotAutoAuthorized() {
        val incomplete=offer("unknown-quality","Magnetic",bitrate=null)
        val retained=A0ManualReviewCandidatePolicy.retain(
            target,listOf(incomplete),profile)
        assertEquals(listOf(incomplete),retained)
        assertFalse(A0AutoCandidateSelectionPolicy.preview(
            target,listOf(incomplete),profile).status==
                A0AutoCandidateSelectionPolicy.Status.PROVISIONAL)
    }

    @Test fun uncertainFilenameCanBeShownForExplicitHumanChoiceNotAuto() {
        val ambiguous=offer("prefix","BREAK EVEN - 01 - Magnetic")
        val retained=A0ManualReviewCandidatePolicy.retain(
            target,listOf(ambiguous),profile)
        assertEquals(listOf(ambiguous),retained)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.MANUAL_REVIEW,
            A0AutoCandidateSelectionPolicy.preview(
                target,listOf(ambiguous),profile).status)
    }

    @Test fun losslessProfileNeverPresentsMP3EvenIfProfileIsNonStrict() {
        val lossless=A0SoulseekQualityProfiles.snapshot(
            DownloadQualityProfile.LOSSLESS)
        val mp3=offer("lossy-peer","Magnetic",320)
        assertTrue(A0ManualReviewCandidatePolicy.retain(
            target,listOf(mp3),lossless).isEmpty())
    }

    @Test fun largeDiscoveryRetainsAtMostSixteenWithoutSavingPeerIdsToString() {
        val choices=(0 until 80).map { offer("peer-$it","Magnetic") }
        val result=A0ManualReviewCandidatePolicy.retain(target,choices,profile)
        assertEquals(16,result.size)
        assertFalse(A0ManualReviewCandidatePolicy.toString().contains("peer-0"))
    }
    @Test fun exactReleasePeerClaimRequiresHumanReviewButMatchingClaimRemainsSelectable() {
        val exact=exactReleaseTarget()
        val matching=offer("matching-release","Magnetic")
        val conflicting=offer("different-release","Magnetic",folderAlbum="ANOTHER ALBUM")
        val automatic=A0AutoCandidateSelectionPolicy.preview(exact,listOf(matching),profile)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.MANUAL_REVIEW,automatic.status)
        assertFalse(automatic.canTransfer)
        assertEquals(listOf(matching),
            A0ManualReviewCandidatePolicy.retain(exact,listOf(matching,conflicting),profile))
    }

}
