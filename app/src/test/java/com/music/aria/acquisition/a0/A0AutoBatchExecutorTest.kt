package com.music.aria.acquisition.a0

import com.music.aria.data.settings.DownloadQualityProfile
import com.music.aria.download.SoulseekBatchPlan
import java.io.File
import java.io.RandomAccessFile
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class A0AutoBatchExecutorTest {
    private val profile=A0SoulseekQualityProfiles.snapshot(DownloadQualityProfile.HIGH_QUALITY)
    private val entries=listOf(
        SoulseekBatchPlan.Entry("1","ILLIT - My World","SUPER REAL ME",120),
        SoulseekBatchPlan.Entry("2","ILLIT - Magnetic","SUPER REAL ME",161),
        SoulseekBatchPlan.Entry("3","ILLIT - Midnight Fiction","SUPER REAL ME",153),
        SoulseekBatchPlan.Entry("4","ILLIT - Lucky Girl Syndrome","SUPER REAL ME",160)
    )
    private fun candidates():List<A0ObservedCandidateHandoff.Choice> {
        val handoff=A0ObservedCandidateHandoff(Socket(),"local",177,true,
            searchPhrase=entries[0].query,requestedAlbum="SUPER REAL ME",
            expectedDurationSeconds=120,qualityProfile=profile,collectReleaseShadow=true)
        val files=entries.map { track ->
            A0SoulseekSearchFile(
                "Shared\\ILLIT\\SUPER REAL ME\\${track.query}.mp3",
                track.durationSeconds!!.toLong()*40_000L,"mp3",
                mapOf(0 to 320,1 to track.durationSeconds))
        }
        handoff.offerParsed(A0SoulseekSearchResponse("album-peer",177,
            files,emptyList(),true,128_000,0),"album-peer")
        return handoff.releaseShadowChoices()
    }
    private fun factory(done:MutableList<String>):
            (SoulseekBatchPlan.Entry)->A0AutoAcquisitionExecutor.Port =
        {entry ->
            object:A0AutoAcquisitionExecutor.Port {
                override fun fetch(
                    candidate:A0ObservedCandidateHandoff.Choice,
                    isCancelled:()->Boolean,
                ):A0AutoAcquisitionExecutor.FetchResult {
                    val file=File.createTempFile("a0-album-test-", ".observed")
                    RandomAccessFile(file,"rw").use {
                        it.setLength(entry.durationSeconds!!.toLong()*40_000L)
                    }
                    return A0AutoAcquisitionExecutor.FetchResult.Received(
                        A0VerifiedByteStager.Receipt(
                            file,file.length(),"a".repeat(64),"ID3_HEADER_ONLY"))
                }
                override fun inspect(
                    receipt:A0VerifiedByteStager.Receipt,
                    expectedExtension:String,
                    isCancelled:()->Boolean,
                )=A0AutoPostTransferTechnicalGate.Decoded(
                    A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",
                    entry.durationSeconds!!.toLong()*1000L,320,44100,null,true)
                override fun publish(
                    receipt:A0VerifiedByteStager.Receipt,
                    safeName:String,
                    isCancelled:()->Boolean,
                ):A0AutoAcquisitionExecutor.PublishResult {
                    done.add(entry.trackId)
                    return A0AutoAcquisitionExecutor.PublishResult.DURABLE
                }
                override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {
                    assertTrue(receipt.file.delete())
                }
            }
        }

    @Test fun oneAlbumSearchCanSupplyFourSerializedPerSlotDownloadJobs() {
        val done=mutableListOf<String>()
        val engine=A0AutoBatchExecutor(factory(done))
        val shared=candidates()
        val report=engine.run(entries,entries.map { shared },emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(4,report.published)
        assertEquals(0,report.manualReview)
        assertEquals(4,report.attempts)
        assertEquals(entries.map {it.trackId},done)
        assertFalse(report.toString().contains("ILLIT"))
    }

    @Test fun missingSongRemainsManualWhileOthersCanPublish() {
        val done=mutableListOf<String>()
        val offered=candidates().filterNot {
            it.claim.filename.contains("Midnight Fiction")
        }
        val report=A0AutoBatchExecutor(factory(done)).run(
            entries,entries.map { offered },emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(3,report.published)
        assertEquals(1,report.manualReview)
        assertEquals(listOf("1","2","4"),done)
    }

    @Test fun accountRevokedAfterFirstPublicationStopsRemainingBatch() {
        val done=mutableListOf<String>()
        val report=A0AutoBatchExecutor(factory(done)).run(
            entries,entries.map { candidates() },emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={done.isEmpty()})
        assertEquals(1,report.published)
        assertEquals(1,report.cancelled)
        assertEquals(2,report.notStarted)
        assertEquals(listOf("1"),done)
    }

    @Test fun defaultOffAndMalformedAlbumNeverCreateTransportPorts() {
        var opened=0
        val factory:(SoulseekBatchPlan.Entry)->A0AutoAcquisitionExecutor.Port={
            opened++
            throw IllegalStateException("Port should not open")
        }
        val engine=A0AutoBatchExecutor(factory)
        val disabled=engine.run(entries,entries.map{candidates()},
            emptySet(),profile,true,false,{false},{true})
        assertEquals(4,disabled.manualReview)
        val invalid=entries.toMutableList().also {it[1]=it[0]}
        val malformed=engine.run(invalid,entries.map{candidates()},
            emptySet(),profile,true,true,{false},{true})
        assertEquals(4,malformed.manualReview)
        assertEquals(0,opened)
    }

    @Test fun samePeerFileCannotSatisfyTwoDistinctCanonicalSlots() {
        val first=entries[1]
        val reprise=first.copy(trackId="reprise")
        val two=listOf(first,reprise)
        val source=candidates()
        val published=mutableListOf<String>()
        val report=A0AutoBatchExecutor(factory(published)).run(
            two,two.map { source },emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(1,report.published)
        assertEquals(1,report.manualReview)
        assertEquals(listOf(first.trackId),published)
    }

    @Test fun closedMultiSearchEvidenceRunsDirectlyThroughSameBatchEngine() {
        val observed=candidates()
        val pool=A0MultiSearchCandidateEvidence(entries,profile)
        pool.add(observed)
        var opened=0
        val blocked=A0AutoBatchExecutor { entry ->
            opened++
            factory(mutableListOf())(entry)
        }
        val before=blocked.runFromEvidence(entries,pool,profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(4,before.manualReview)
        assertEquals(0,opened)
        pool.stop()
        val done=mutableListOf<String>()
        val report=A0AutoBatchExecutor(factory(done)).runFromEvidence(
            entries,pool,profile,userRequested=true,optedIn=true,
            isCancelled={false},stillAuthorized={true})
        assertEquals(4,report.published)
        assertEquals(4,report.attempts)
        assertEquals(entries.map {it.trackId},done)
        val other=entries.map{it.copy(album="UNRELATED RELEASE")}
        assertEquals(4,A0AutoBatchExecutor(factory(done)).runFromEvidence(
            other,pool,profile,userRequested=true,optedIn=true,
            isCancelled={false},stillAuthorized={true}).manualReview)
        assertEquals(4,done.size)
    }

    @Test fun uncertainCommitStopsAlbumWithoutInitiatingRemainingTracks() {
        var published=0
        val fakeFactory:(SoulseekBatchPlan.Entry)->A0AutoAcquisitionExecutor.Port={
            entry ->
            object:A0AutoAcquisitionExecutor.Port {
                override fun fetch(candidate:A0ObservedCandidateHandoff.Choice,
                    isCancelled:()->Boolean):A0AutoAcquisitionExecutor.FetchResult {
                    val scratch=File.createTempFile("a0-uncertain-", ".observed")
                    RandomAccessFile(scratch,"rw").use { it.setLength(
                        entry.durationSeconds!!.toLong()*40_000L) }
                    return A0AutoAcquisitionExecutor.FetchResult.Received(
                        A0VerifiedByteStager.Receipt(scratch,scratch.length(),
                            "a".repeat(64),"ID3_HEADER_ONLY"))
                }
                override fun inspect(receipt:A0VerifiedByteStager.Receipt,
                    expectedExtension:String,isCancelled:()->Boolean)=
                    A0AutoPostTransferTechnicalGate.Decoded(
                        A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",
                        entry.durationSeconds!!.toLong()*1000L,320,44100,null,true)
                override fun publish(receipt:A0VerifiedByteStager.Receipt,
                    safeName:String,isCancelled:()->Boolean)
                    :A0AutoAcquisitionExecutor.PublishResult {
                    published++
                    return A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN
                }
                override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {
                    assertTrue(receipt.file.delete())
                }
            }
        }
        val shared=candidates()
        val report=A0AutoBatchExecutor(fakeFactory).run(
            entries,entries.map{shared},emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(1,report.needsReconciliation)
        assertEquals(3,report.notStarted)
        assertEquals(0,report.published)
        assertEquals(1,published)
    }

    @Test fun eachResolvedSlotEmitsOneOrderedProgressEventWithoutPeerData() {
        val observed=mutableListOf<Pair<Int,A0AutoBatchExecutor.TrackStatus>>()
        val finished=mutableListOf<String>()
        val shared=candidates()
        val report=A0AutoBatchExecutor(factory(finished)).run(
            entries,entries.map { shared },setOf(1),profile,
            userRequested=true,optedIn=true,
            isCancelled={false},stillAuthorized={true},
            onSlotResolved={index,status -> observed.add(index to status)}
        )
        assertEquals(4,report.results.size)
        assertEquals((0..3).toList(),observed.map { it.first })
        assertEquals(report.results,observed.map { it.second })
        assertEquals(3,finished.size)
        assertFalse(observed.toString().contains("album-peer"))
    }

    @Test fun attemptedTimeoutIsNotOfferedAsFalseManualRecoveryOrAbortSiblings() {
        val attempts=mutableListOf<String>()
        val source=candidates()
        val portFactory:(SoulseekBatchPlan.Entry)->A0AutoAcquisitionExecutor.Port =
            { entry ->
                if(entry.trackId=="1")object:A0AutoAcquisitionExecutor.Port {
                    override fun fetch(
                        candidate:A0ObservedCandidateHandoff.Choice,
                        isCancelled:()->Boolean,
                    ):A0AutoAcquisitionExecutor.FetchResult {
                        attempts.add(entry.trackId)
                        throw java.net.SocketTimeoutException("Peer did not answer")
                    }
                    override fun inspect(receipt:A0VerifiedByteStager.Receipt,
                        expectedExtension:String,isCancelled:()->Boolean)=null
                    override fun publish(receipt:A0VerifiedByteStager.Receipt,
                        safeName:String,isCancelled:()->Boolean)=
                        A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
                    override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {}
                } else factory(attempts)(entry)
            }
        val report=A0AutoBatchExecutor(portFactory).run(
            entries.take(2),entries.take(2).map { source },emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},stillAuthorized={true})
        assertEquals(listOf(
            A0AutoBatchExecutor.TrackStatus.ATTEMPT_FAILED,
            A0AutoBatchExecutor.TrackStatus.PUBLISHED),report.results)
        assertEquals(1,report.attemptFailures)
        assertEquals(0,report.manualReview)
        assertEquals(listOf("1","2"),attempts)
    }

    @Test fun canonicalCatalogRejectionRemainsManualReviewAndNeverFetches() {
        var fetches=0
        val port=object:A0AutoAcquisitionExecutor.Port {
            override fun canonicalPreflight()=
                A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET
            override fun fetch(candidate:A0ObservedCandidateHandoff.Choice,
                isCancelled:()->Boolean):A0AutoAcquisitionExecutor.FetchResult {
                fetches++
                error("stale canonical target must not start P/F")
            }
            override fun inspect(receipt:A0VerifiedByteStager.Receipt,
                expectedExtension:String,isCancelled:()->Boolean)=null
            override fun publish(receipt:A0VerifiedByteStager.Receipt,
                safeName:String,isCancelled:()->Boolean)=
                A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
            override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {}
        }
        val report=A0AutoBatchExecutor { port }.run(
            entries.take(1),listOf(candidates()),emptySet(),profile,
            userRequested=true,optedIn=true,isCancelled={false},stillAuthorized={true})
        assertEquals(listOf(A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW),report.results)
        assertEquals(0,report.attempts)
        assertEquals(0,fetches)
    }

    @Test fun truncatedSlotIsNotAutomaticallyDownloaded() {
        val done=mutableListOf<String>()
        val report=A0AutoBatchExecutor(factory(done)).run(
            entries,entries.map{candidates()},setOf(1),profile,
            userRequested=true,optedIn=true,isCancelled={false},
            stillAuthorized={true})
        assertEquals(3,report.published)
        assertEquals(1,report.manualReview)
        assertFalse("Clipped track may not run",done.contains("2"))
    }
}
