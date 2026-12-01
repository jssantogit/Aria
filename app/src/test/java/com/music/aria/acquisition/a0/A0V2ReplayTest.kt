package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2Replay.Label
import com.music.aria.acquisition.a0.A0V2Replay.Outcome
import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class A0V2ReplayTest {
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
        preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
        allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),
        minBitrateKbps=192,strict=true)
    private val target=SoulseekBatchPlan.Entry("fixture","ILLIT - Magnetic","SUPER REAL ME",161)
    private fun offer(peer:String,name:String,folder:String,rate:Int=192):A0ObservedCandidateHandoff.Choice {
        val socket=Socket()
        return try {
            val holder=A0ObservedCandidateHandoff(socket,"local",177,true,
                searchPhrase=target.query,requestedAlbum=target.album,
                expectedDurationSeconds=161,qualityProfile=quality,collectReleaseShadow=true)
            val file=A0SoulseekSearchFile("$folder\\$name",161L*rate*125,"mp3",mapOf(0 to rate,1 to 161))
            assertTrue(holder.offerParsed(A0SoulseekSearchResponse(peer,177,listOf(file),
                emptyList(),true,128_000,0),peer))
            holder.releaseShadowChoices().single()
        } finally { socket.close() }
    }
    @Test fun sameObservedOfferReplayedAgainstBothPolicies() {
        val correct=offer("a","ILLIT - Magnetic.mp3","Shared\\ILLIT\\SUPER REAL ME")
        val remix=offer("b","ILLIT - Magnetic (Remix).mp3","Shared\\ILLIT\\SUPER REAL ME")
        val report=A0V2Replay.evaluate(target,quality,listOf(correct,remix),
            listOf(Label.COMPATIBLE,Label.INCOMPATIBLE))
        assertEquals(Outcome.COMPATIBLE_UNSELECTED,report.v1)
        assertEquals(Outcome.CORRECT,report.v2)
        assertEquals(1,report.compatible)
        assertFalse(report.invalid)
        assertFalse(report.toString().contains("Magnetic"))
        val summary=A0V2Replay.summarize(listOf(report),v2=true)
        assertEquals(1,summary.correct)
        assertEquals(0,summary.wrong)
        assertEquals(1.0,summary.precision!!,0.0)
    }
    @Test fun directoryContextAndMissingArtistAreNotConfused() {
        val known=offer("a","Magnetic.mp3","Shared\\ILLIT\\SUPER REAL ME")
        val unknown=offer("b","Magnetic.mp3","Shared\\Favorites")
        val wrong=offer("c","Other - Magnetic.mp3","Shared\\ILLIT\\SUPER REAL ME")
        val intent=A0V2EvidenceExtractor.intent(target,quality)!!
        fun extract(c:A0ObservedCandidateHandoff.Choice)=A0V2EvidenceExtractor.extract(target,intent,c).identity
        assertEquals(Signal.SUPPORTED,extract(known).artist)
        assertEquals(Signal.UNKNOWN,extract(unknown).artist)
        assertEquals(Signal.CONTRADICTED,extract(wrong).artist)
        assertEquals(Signal.UNKNOWN,extract(unknown).releaseContext)
    }
    @Test fun recoveryGroupsSamePeerFolderAndDoesNotAuthorizeNetwork() {
        val a=offer("peer","ILLIT - Magnetic.mp3","Shared\\Favorites")
        val b=offer("peer","01 - ILLIT - Magnetic.mp3","Shared\\Favorites")
        val intent=A0V2EvidenceExtractor.intent(target,quality)!!
        val observations=listOf(a,b)
        val decision=A0V2SelectionPolicy.preview(intent,
            observations.map { A0V2EvidenceExtractor.extract(target,intent,it) })
        assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,decision.status)
        assertTrue(decision.assessments.all { it.unknown==setOf(A0V2SelectionPolicy.Reason.RELEASE_CONTEXT) })
        val plan=A0V2RecoveryPlanner.plan(decision,observations)
        assertEquals(1,plan.steps.size)
        assertEquals(setOf(0,1),plan.steps.single().candidateIndices.toSet())
        assertEquals(A0V2RecoveryPlanner.Action.INSPECT_CONTEXT,plan.steps.single().action)
        assertFalse(plan.authorizesNetwork)
    }
    @Test fun unknownJudgmentsAndIncompleteInputsNeverInflatePrecision() {
        val choice=offer("a","ILLIT - Magnetic.mp3","Shared\\ILLIT\\SUPER REAL ME")
        val report=A0V2Replay.evaluate(target,quality,listOf(choice),listOf(Label.UNKNOWN))
        assertEquals(Outcome.UNJUDGED,report.v2)
        val incomplete=A0V2Replay.evaluate(target,quality,listOf(choice),listOf(Label.COMPATIBLE),true)
        assertTrue(incomplete.invalid)
        val metrics=A0V2Replay.summarize(listOf(report,incomplete),v2=true)
        assertEquals(1,metrics.invalid)
        assertEquals(1,metrics.unjudged)
        assertNull(metrics.precision)
        assertEquals(1.0,metrics.selectionRate!!,0.0)
        assertEquals(0.0,metrics.judgmentCoverage!!,0.0)
        assertEquals(0.0,metrics.precisionLowerBound!!,0.0)
        assertEquals(1.0,metrics.precisionUpperBound!!,0.0)
    }

    @Test fun conflictingLabelsOrClaimsForSamePathInvalidateReplay() {
        val first=offer("a","ILLIT - Magnetic.mp3","Shared\\\\ILLIT\\\\SUPER REAL ME")
        val second=offer("a","ILLIT - Magnetic.mp3","Shared\\\\ILLIT\\\\SUPER REAL ME",320)
        assertTrue(A0V2Replay.evaluate(target,quality,listOf(first,first),
            listOf(Label.COMPATIBLE,Label.INCOMPATIBLE)).invalid)
        assertTrue(A0V2Replay.evaluate(target,quality,listOf(first,second),
            listOf(Label.COMPATIBLE,Label.COMPATIBLE)).invalid)
        assertFalse(A0V2Replay.evaluate(target,quality,listOf(first,first),
            listOf(Label.COMPATIBLE,Label.COMPATIBLE)).invalid)
    }

    @Test fun unknownSelectionsAreVisibleAlongsideJudgedPrecision() {
        val metrics=A0V2Replay.Metrics(10,1,3,1,2,2,1)
        assertEquals(9,metrics.validCases)
        assertEquals(6,metrics.selected)
        assertEquals(0.75,metrics.precision!!,0.0)
        assertEquals(4.0/6.0,metrics.judgmentCoverage!!,0.0)
        assertEquals(0.5,metrics.precisionLowerBound!!,0.0)
        assertEquals(5.0/6.0,metrics.precisionUpperBound!!,0.0)
        assertEquals(6.0/9.0,metrics.selectionRate!!,0.0)
    }

    @Test fun recoveryBudgetCountsDistinctFoldersRatherThanRepeatedOffers() {
        val same=(1..5).map {
            offer("peer","0"+it+" - ILLIT - Magnetic.mp3","Shared\\Favorites")
        }
        val b=offer("second","ILLIT - Magnetic.mp3","Shared\\Favorites")
        val c=offer("third","ILLIT - Magnetic.mp3","Shared\\Favorites")
        val d=offer("fourth","ILLIT - Magnetic.mp3","Shared\\Favorites")
        val offers=same+listOf(b,c,d)
        val intent=A0V2EvidenceExtractor.intent(target,quality)!!
        val decision=A0V2SelectionPolicy.preview(intent,
            offers.map { A0V2EvidenceExtractor.extract(target,intent,it) })
        assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,decision.status)
        assertTrue(decision.assessments.all { it.unknown==setOf(A0V2SelectionPolicy.Reason.RELEASE_CONTEXT) })
        val plan=A0V2RecoveryPlanner.plan(decision,offers)
        assertEquals(3,plan.steps.size)
        assertEquals(listOf(0,1,2),plan.steps[0].candidateIndices)
        assertEquals(listOf(5),plan.steps[1].candidateIndices)
        assertEquals(listOf(6),plan.steps[2].candidateIndices)
        assertFalse(plan.authorizesNetwork)
        assertTrue(plan.steps.sumOf { it.candidateIndices.size }<=9)
    }

    @Test fun unknownArtistAndReleaseContextDoNotReserveFolderBudget() {
        val observations=listOf(offer("peer","Magnetic.mp3","Shared\\Favorites"),
            offer("peer","01 - Magnetic.mp3","Shared\\Favorites"))
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(target,quality))
        val decision=A0V2SelectionPolicy.preview(intent,
            observations.map { A0V2EvidenceExtractor.extract(target,intent,it) })
        assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,decision.status)
        assertTrue(decision.assessments.all {
            A0V2SelectionPolicy.Reason.ARTIST in it.unknown })
        assertTrue(A0V2RecoveryPlanner.plan(decision,observations).steps.isEmpty())
    }
}
