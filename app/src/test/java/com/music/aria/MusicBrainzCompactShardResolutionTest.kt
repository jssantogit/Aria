package com.music.aria

import com.music.aria.data.catalog.metadata.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Pure resolution contracts: no real MBIDs, network or production callers. */
class MusicBrainzCompactShardResolutionTest {
    private fun id(n: Long) = UUID(0x4000L, Long.MIN_VALUE + n)
    private val tag = "synthetic genre"
    private val snapshot = 1_800_000_000L
    private val descriptor = MusicBrainzCompactShardDescriptor(id(900), tag, snapshot, 12, "0".repeat(64))
    private fun row(n: Long, votes: Int, lead: Long) =
        MusicBrainzCompactCandidate(id(n), votes, listOf(id(lead)))
    private val rows = listOf(
        row(1, 5, 100), row(2, 4, 100), row(3, 4, 200), row(4, 4, 300), row(5, 3, 400),
    )
    private fun verified(candidates: List<MusicBrainzCompactCandidate> = rows) =
        MusicBrainzCompactShardRead.Available(
            MusicBrainzCompactShard(descriptor, candidates.size, null, 0, 0, candidates),
        )
    private fun proof(candidate: MusicBrainzCompactCandidate, votes: Int = candidate.netVotes) =
        MusicBrainzShardCurrentProof(candidate.recordingMbid, "Track ${candidate.recordingMbid}",
            "Artist ${candidate.orderedArtistMbids.first()}", candidate.orderedArtistMbids,
            MusicBrainzRecordingTagEvidence(tag, votes), false, id(901),
            snapshot+60, id(902), "Album")
    private fun observed(candidate: MusicBrainzCompactCandidate, votes: Int = candidate.netVotes) =
        MusicBrainzShardLookup.Observed(proof(candidate, votes))
    private suspend fun resolve(
        candidates: List<MusicBrainzCompactCandidate> = rows,
        limit: Int = 3,
        budget: Int = 5,
        allowed: () -> Boolean = { true },
        clock: () -> Long = { snapshot + 60 },
        lookup: suspend (MusicBrainzCompactCandidate) -> MusicBrainzShardLookup = { observed(it) },
    ) = resolveMusicBrainzCompactShard(verified(candidates), limit, budget, 3600, clock, allowed) { mbid ->
        lookup(candidates.single { it.recordingMbid == mbid })
    }

    @Test fun approvedSupplementRunsAfterLegacyAndNeverLooksUpUnsignedCandidates() = runBlocking {
        val attempted = mutableListOf<UUID>()
        val result = resolveMusicBrainzCompactShard(verified(), 3, 5, 3600,
            { snapshot + 60 }, { true }, supplementalRecordingMbids = setOf(id(2), id(5), id(77))) { mbid ->
            attempted += mbid
            observed(rows.single { it.recordingMbid == mbid })
        }
        assertEquals(listOf(id(1), id(3), id(4), id(2), id(5)), attempted)
        assertEquals(resolve().candidates, result.candidates.take(3))
        assertEquals(setOf(id(2), id(5)), result.supplementalRecordingMbids)
        assertEquals(5, result.attemptedLookups)
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED, result.status)
    }

    @Test fun supplementSharesBudgetAndRejectsUnverifiedRecording() = runBlocking {
        val result = resolveMusicBrainzCompactShard(verified(), 3, 4, 3600,
            { snapshot + 60 }, { true }, supplementalRecordingMbids = setOf(id(2), id(5))) { mbid ->
            val chosen = rows.single { it.recordingMbid == mbid }
            if (mbid == id(2)) MusicBrainzShardLookup.Observed(proof(chosen).copy(isVideo = true))
            else observed(chosen)
        }
        assertEquals(resolve().candidates, result.candidates)
        assertEquals(1, result.rejectedEvidence)
        assertEquals(4, result.attemptedLookups)
        assertTrue(result.supplementalRecordingMbids.isEmpty())
    }

    @Test fun exactOfficialReleaseGroupIdentityIsRequiredForEveryAcceptedCandidate() = runBlocking {
        val candidate=rows.first()
        val invalid=listOf(
            proof(candidate).copy(officialAudioReleaseGroup=null),
            proof(candidate).copy(officialAudioReleaseGroup=UUID(0L,0L)),
            proof(candidate).copy(officialAudioReleaseGroupPrimaryType=null),
            proof(candidate).copy(officialAudioReleaseGroupPrimaryType="Other"),
        )
        for (observedProof in invalid) {
            val result=resolve(candidates=listOf(candidate),limit=1,budget=1) {
                MusicBrainzShardLookup.Observed(observedProof)
            }
            assertTrue(result.candidates.isEmpty())
            assertEquals(1,result.rejectedEvidence)
        }
    }

    @Test fun progressivePublicationContainsOnlyVerifiedCandidatesInFinalOrder() = runBlocking {
        val progress = mutableListOf<MusicBrainzShardResolution>()
        val final = resolveMusicBrainzCompactShard(verified(), 3, 5, 3600,
            { snapshot + 60 }, { true }, onProgress = { progress += it }) { mbid ->
            observed(rows.single { it.recordingMbid == mbid })
        }
        assertEquals(listOf(1, 2), progress.map { it.candidates.size })
        assertTrue(progress.all { it.status == MusicBrainzShardResolutionStatus.IN_PROGRESS })
        progress.forEach { partial -> assertEquals(final.candidates.take(partial.candidates.size), partial.candidates) }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED, final.status)
    }

    @Test fun progressivePublicationNeverEmitsRejectedOrRevokedCandidate() = runBlocking {
        var allowed = true
        val progress = mutableListOf<MusicBrainzShardResolution>()
        val final = resolveMusicBrainzCompactShard(verified(), 3, 5, 3600,
            { snapshot + 60 }, { allowed }, onProgress = { progress += it }) { mbid ->
            if (mbid != id(1)) allowed = false
            observed(rows.single { it.recordingMbid == mbid })
        }
        assertEquals(1, progress.size)
        assertEquals(id(1), progress.single().candidates.single().candidate.recordingMbid)
        assertEquals(MusicBrainzShardResolutionStatus.NOT_AUTHORIZED, final.status)
        assertTrue(final.candidates.isEmpty())
    }

    @Test fun strictVoteTiersAndLeadDiversityPreserveSnapshotRanking() = runBlocking {
        val r = resolve { observed(it, if (it.recordingMbid == id(1)) 1 else 99) }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED, r.status)
        assertEquals(listOf(id(1), id(3), id(4)), r.candidates.map { it.candidate.recordingMbid })
        assertEquals(listOf(5,4,4), r.candidates.map { it.candidate.netVotes })
        assertEquals(listOf(1,99,99), r.candidates.map { it.currentNetVotes })
        assertEquals(3, r.attemptedLookups)
        assertEquals(r, resolve(candidates=rows.reversed()) { observed(it, if (it.recordingMbid == id(1)) 1 else 99) })
    }

    @Test fun artistDiversityFloorCanStepDownVoteTiersBeforeRepeatingArtists() = runBlocking {
        val candidates=listOf(
            row(10,10,100),row(11,10,100),row(12,10,200),row(13,10,200),
            row(14,9,300),row(15,9,400),row(16,8,500),row(17,7,600),
            row(18,6,700),row(19,5,800),row(20,4,100),row(21,3,200),
        )
        val result=resolve(candidates,limit=12,budget=12)
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED,result.status)
        assertEquals(8,result.minimumDistinctArtists)
        assertEquals(8,result.distinctArtistCount)
        assertTrue(result.artistDiversityFloorReached)
        assertEquals(listOf(10,10,9,9,8,7,6,5,10,10,4,3),
            result.candidates.map { it.candidate.netVotes })
        assertEquals(listOf(100L,200L,300L,400L,500L,600L,700L,800L,100L,200L,100L,200L),
            result.candidates.map { it.candidate.orderedArtistMbids.first().leastSignificantBits - Long.MIN_VALUE })
    }

    @Test fun failedLookupsDoNotCountTowardArtistDiversityFloor() = runBlocking {
        val candidates=(1L..10L).map { row(it,20-it.toInt(),100+it) }
        val result=resolve(candidates,limit=8,budget=10) {
            if (it.recordingMbid==id(1) || it.recordingMbid==id(2))
                MusicBrainzShardLookup.Unavailable
            else observed(it)
        }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS,result.status)
        assertEquals(10,result.attemptedLookups)
        assertEquals(2,result.unavailableLookups)
        assertEquals(8,result.distinctArtistCount)
        assertTrue(result.artistDiversityFloorReached)
    }

    @Test fun unresolvedArtistFloorIsReportedWithoutDiscardingBestEffortResults() = runBlocking {
        val candidates=listOf(row(1,9,100),row(2,8,100),row(3,7,200),row(4,6,200))
        val result=resolve(candidates,limit=4,budget=4)
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED,result.status)
        assertEquals(4,result.minimumDistinctArtists)
        assertEquals(2,result.distinctArtistCount)
        assertFalse(result.artistDiversityFloorReached)
    }

    @Test fun identityCreditTagAndAudioEvidenceAreHardGates() = runBlocking {
        for (alter in listOf<(MusicBrainzShardCurrentProof) -> MusicBrainzShardCurrentProof>(
            { it.copy(recordingMbid=id(999)) },
            { it.copy(title=" ") },
            { it.copy(title="Dance Practice") },
            { it.copy(title="Music Video Version") },
            { it.copy(artistDisplay="") },
            { it.copy(orderedArtistMbids=null) },
            { it.copy(orderedArtistMbids=listOf(id(999))) },
            { it.copy(currentTag=null) },
            { it.copy(currentTag=MusicBrainzRecordingTagEvidence("other genre",10)) },
            { it.copy(currentTag=MusicBrainzRecordingTagEvidence(tag,0)) },
            { it.copy(isVideo=true) },
            { it.copy(isVideo=null) },
            { it.copy(officialAudioRelease=null) },
            { it.copy(officialAudioRelease=UUID(0L,0L)) },
        )) {
            val r = resolve(limit=1) {
                MusicBrainzShardLookup.Observed(if (it.recordingMbid==id(1)) alter(proof(it)) else proof(it))
            }
            assertEquals(1, r.rejectedEvidence)
            assertEquals(2, r.attemptedLookups)
            assertNotEquals(id(1), r.candidates.single().candidate.recordingMbid)
        }
    }

    @Test fun partialLookupCannotBecomeNegativeGenreEvidenceOrCompleteRanking() = runBlocking {
        val r = resolve(limit=3) {
            if (it.recordingMbid==id(1)) MusicBrainzShardLookup.Unavailable else observed(it)
        }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS,r.status)
        assertEquals(1,r.unavailableLookups)
        assertEquals(4,r.attemptedLookups)
        val partial=resolve(limit=3,budget=2) { MusicBrainzShardLookup.Unavailable }
        assertEquals(MusicBrainzShardResolutionStatus.PARTIAL_SOURCE,partial.status)
        assertTrue(partial.candidates.isEmpty())
        assertEquals(0,partial.rejectedEvidence)
    }

    @Test fun exhaustedCandidatePoolIsDistinctFromLookupBudget() = runBlocking {
        val budget=resolve(limit=3,budget=2)
        assertEquals(MusicBrainzShardResolutionStatus.LOOKUP_BUDGET_EXHAUSTED,budget.status)
        assertEquals(2,budget.candidates.size)
        val exhausted=resolve(candidates=rows.take(2),limit=3,budget=5)
        assertEquals(MusicBrainzShardResolutionStatus.CANDIDATES_EXHAUSTED,exhausted.status)
        assertEquals(2,exhausted.candidates.size)
    }

    @Test fun revokedPermissionClearsEarlierResultsAndStopsFurtherLookups() = runBlocking {
        var allowed=true
        var calls=0
        val r=resolve(allowed={allowed}) {
            calls++
            if(calls==2) allowed=false
            observed(it)
        }
        assertEquals(MusicBrainzShardResolutionStatus.NOT_AUTHORIZED,r.status)
        assertTrue(r.candidates.isEmpty())
        assertEquals(2,calls)
        val disabled=resolve(allowed={false}) { error("unexpected lookup") }
        assertEquals(0,disabled.attemptedLookups)
        assertTrue(disabled.candidates.isEmpty())
    }

    @Test fun expiredDuringLookupClearsEarlierResults() = runBlocking {
        var now=snapshot+1
        var calls=0
        val r=resolve(clock={now}) {
            calls++
            if(calls==2) now=snapshot+3601
            observed(it)
        }
        assertEquals(MusicBrainzShardResolutionStatus.STALE_OR_FUTURE,r.status)
        assertTrue(r.candidates.isEmpty())
        assertEquals(2,calls)
    }

    @Test fun acceptedCandidateCarriesItsOwnObservationTimeAfterEarlierUnavailableLookup() = runBlocking {
        var now=snapshot+1
        var calls=0
        val r=resolve(limit=1,budget=3,clock={now}) {
            calls++
            if(calls==1) {
                now+=500
                MusicBrainzShardLookup.Unavailable
            } else {
                now+=10
                MusicBrainzShardLookup.Observed(proof(it).copy(observedAtEpochSeconds=now))
            }
        }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS,r.status)
        assertEquals(2,calls)
        assertEquals(now,r.candidates.single().observedAtEpochSeconds)
    }

    @Test fun candidateFreshnessStartsAtRecordingProofNotLaterReleaseCompletion() = runBlocking {
        val proofStarted=snapshot+100
        val completed=snapshot+700
        val r=resolve(limit=1,clock={completed}) {
            MusicBrainzShardLookup.Observed(proof(it).copy(observedAtEpochSeconds=proofStarted))
        }
        assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED,r.status)
        assertEquals(proofStarted,r.candidates.single().observedAtEpochSeconds)
    }

    @Test fun cancellationIsNotClassifiedAsUpstreamAbsence() = runBlocking {
        var calls=0
        try {
            resolve {
                calls++
                throw CancellationException("synthetic cancellation")
            }
            fail("cancellation swallowed")
        } catch (_: CancellationException) {
            assertEquals(1,calls)
        }
    }
}
