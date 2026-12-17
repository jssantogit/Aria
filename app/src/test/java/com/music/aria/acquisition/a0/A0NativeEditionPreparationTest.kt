package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.download.SoulseekBatchPlan
import org.junit.Assert.*
import org.junit.Test

class A0NativeEditionPreparationTest {
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()

    @Test fun exactNamespaceAndResourceTypeNeverBecomeAnotherProvider() {
        assertEquals(A0NativeEditionPreparation.Target.Itunes("br",123),
            A0NativeEditionPreparation.parse("itunes:br:album:123"))
        assertEquals(A0NativeEditionPreparation.Target.AppleMusic("jp","123"),
            A0NativeEditionPreparation.parse("apple_music_web:jp:album:123"))
        val mbid="541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
        assertEquals(A0NativeEditionPreparation.Target.MusicBrainz(mbid),
            A0NativeEditionPreparation.parse("musicbrainz:release:$mbid"))
        assertNull(A0NativeEditionPreparation.parse("musicbrainz:release-group:$mbid"))
        assertEquals(A0NativeEditionPreparation.Target.Discogs(123),
            A0NativeEditionPreparation.parse("discogs:release:123"))
        for(key in listOf("123","Fixture Album","itunes:br:track:123",
            "itunes:BR:album:123","itunes:br:album:0123","itunes:br:album:9223372036854775808",
            "apple_music_web:br:playlist:123","apple_music_web:br:song:123",
            "apple_music_web:br:album:1234567890123","discogs:master:123",
            "discogs:release:123:position:1","discogs:release:0"," discogs:release:123",
            "catalog:RELEASE:541adf5a-48d4-4f7b-a7bb-afd3cea5af27",
            "apple_music_web:br:album:123\n")) {
            assertNull(key,A0NativeEditionPreparation.parse(key))
        }
    }

    @Test fun deniedOrMalformedExplicitRequestDoesNotDispatchAndFailureDoesNotFallback()=runBlocking {
        var calls=0
        val resolver=A0NativeEditionPreparation { target,_,_,_ ->
            assertEquals(A0NativeEditionPreparation.Target.Discogs(123),target)
            calls++
            null
        }
        assertNull(resolver.prepare("discogs:release:123",false,quality,{true}))
        assertNull(resolver.prepare("discogs:master:123",true,quality,{true}))
        assertNull(resolver.prepare("discogs:release:123",true,quality,{false}))
        assertEquals(0,calls)
        assertNull(resolver.prepare("discogs:release:123",true,quality,{true}))
        assertEquals(1,calls)
    }

    @Test fun selectedProviderAndQualityAreRetainedUntilIrreversibleRevocation()=runBlocking {
        var calls=0
        var refreshes=0
        var current=true
        var refreshValid=true
        val revisions=mutableListOf<String>()
        val resolver=A0NativeEditionPreparation { target,revision,snapshot,isCurrent ->
            assertEquals(A0NativeEditionPreparation.Target.AppleMusic("br","123"),target)
            assertSame(quality,snapshot)
            assertTrue(isCurrent())
            calls++
            revisions.add(revision)
            A0NativeEditionPreparation.Observation(1, refresh = {
                refreshes++
                refreshValid && isCurrent()
            })
        }
        val first=checkNotNull(resolver.prepare("apple_music_web:br:album:123",true,quality,{current}))
        assertEquals(1,first.trackCount)
        assertFalse(first.authorizesTransfer)
        assertFalse(first.authorizesPublication)
        assertTrue(first.revalidate())
        assertEquals(1,calls)
        current=false
        assertFalse(first.revalidate())
        current=true
        assertFalse(first.revalidate())
        assertEquals(1,refreshes)
        val second=checkNotNull(resolver.prepare("apple_music_web:br:album:123",true,quality,{current}))
        assertEquals(2,revisions.distinct().size)
        refreshValid=false
        assertFalse(second.revalidate())
        refreshValid=true
        assertFalse(second.revalidate())
        assertEquals(2,refreshes)
        assertEquals(2,calls)
        assertFalse(second.javaClass.methods.any { java.util.List::class.java.isAssignableFrom(it.returnType) })
    }

    private data class TestLeases(
        val gate:ProviderPolicyGate,
        val source:ProviderReadLease,
        val download:ProviderReadLease,
        val sourceKey:ProviderKey,
        val downloadKey:ProviderKey,
    )

    private fun leases():TestLeases {
        val source=ProviderKey("itunes")
        val download=ProviderKey("soulseek")
        val descriptors=listOf(
            ProviderDescriptor(source,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY),
            ProviderDescriptor(download,setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY),
        )
        val policy=ProviderCapabilityPolicy(descriptors,mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(source,true,0)),
            ProviderCapability.DOWNLOAD to listOf(ProviderChoice(download,true,0)),
        ))
        val gate=ProviderPolicyGate(policy)
        return TestLeases(
            gate,
            checkNotNull(ProviderReadLease.acquire(gate,listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to source))),
            checkNotNull(ProviderReadLease.acquire(gate,listOf(
                ProviderCapability.DOWNLOAD to download))),
            source,download,
        )
    }

    @Test fun queueCommitUsesOnlyTheOriginalProviderAndDownloadLeasesAndIsOneShot()=runBlocking {
        val leases=leases()
        val entry=SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180)
        var queued=0
        var observations=0
        val resolver=A0NativeEditionPreparation { target,_,_,isCurrent ->
            assertEquals(A0NativeEditionPreparation.Target.Itunes("br",123),target)
            A0NativeEditionPreparation.Observation(1,{isCurrent()}) { downloadLease,expectedGeneration,queueCurrent,queue ->
                assertEquals(73L,expectedGeneration)
                observations++
                leases.source.commitWith(downloadLease) {
                    queueCurrent() && queue(listOf(entry))
                }
            }
        }
        val preview=checkNotNull(resolver.prepare(
            "itunes:br:album:123",true,quality,
            {leases.source.isCurrent() && leases.download.isCurrent()},
            commitLease=leases.download,expectedDownloadGeneration=73L,
        ))
        assertFalse(preview.authorizesTransfer)
        assertFalse(preview.authorizesPublication)
        assertTrue(preview.submit { entries,generation,sourceKey ->
            assertEquals(listOf(entry),entries)
            assertEquals(73L,generation)
            assertEquals("itunes:br:album:123",sourceKey)
            assertTrue(leases.source.isCurrent())
            assertTrue(leases.download.isCurrent())
            queued++
            true
        })
        assertEquals(1,observations)
        assertEquals(1,queued)
        assertFalse(preview.submit { _,_,_ -> queued++; true })
        assertEquals(1,queued)
        assertFalse(preview.revalidate())
    }

    @Test fun retainedEvidenceTicketIsIndependentOfMenuButNotProviderRevisionOrRoute()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        var routeCurrent=true
        var routeChecks=0
        var workerRefreshes=0
        val entries=listOf(SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180))
        val consent=A0AndroidAutoConsent.Ticket(73L,11L)
        val resolver=A0NativeEditionPreparation { _,_,_,current ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={ workerRefreshes++; current() },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{
            routeChecks++
            routeCurrent
        },commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var captured:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { batch,_,_,evidence ->
            assertEquals(entries,batch)
            captured=evidence
            true
        })
        val ticket=checkNotNull(captured)
        val checksAtQueueCommit=routeChecks
        routeCurrent=false
        assertFalse(preview.revalidate())
        assertTrue(ticket.isCurrentFor(key,leases.gate,entries.map { it.copy() },73L,consent))
        assertFalse(ticket.isCurrentFor(key,leases.gate,entries,73L,A0AndroidAutoConsent.Ticket(73L,12L)))
        assertFalse(ticket.isCurrentFor(key,leases.gate,entries,73L,null))
        assertFalse(ticket.isCurrentFor("itunes:br:album:456",leases.gate,entries,73L,consent))
        assertFalse(ticket.isCurrentFor(key,this@A0NativeEditionPreparationTest.leases().gate,entries,73L,consent))
        assertFalse(ticket.isCurrentFor(key,leases.gate,entries,74L,consent))
        assertFalse(ticket.isCurrentFor(key,leases.gate,emptyList(),73L,consent))
        assertFalse(ticket.isCurrentFor(key,leases.gate,
            listOf(entries.single().copy(query="Fixture Artist - Other Song")),73L,consent))
        assertFalse(ticket.isCurrentFor(key,leases.gate,entries+entries,73L,consent))
        assertFalse(ticket.isClaimedFor(key,leases.gate,entries,73L,consent))
        assertTrue(ticket.claim(key,leases.gate,entries,73L,consent) { true })
        assertNull(ticket.claimRefusal)
        assertEquals(checksAtQueueCommit,routeChecks)
        assertEquals(1,workerRefreshes)
        assertFalse(ticket.isCurrentFor(key,leases.gate,entries,73L,consent))
        assertTrue(ticket.isClaimedFor(key,leases.gate,entries,73L,consent))
        assertFalse(ticket.claim(key,leases.gate,entries,73L,consent) { true })
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED,
            ticket.claimRefusal)
        assertEquals(1,workerRefreshes)
        val descriptors=listOf(
            ProviderDescriptor(leases.sourceKey,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY),
            ProviderDescriptor(leases.downloadKey,setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY),
        )
        fun policy(enabled:Boolean)=ProviderCapabilityPolicy(descriptors,mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(leases.sourceKey,enabled,0)),
            ProviderCapability.DOWNLOAD to listOf(ProviderChoice(leases.downloadKey,true,0)),
        ))
        leases.gate.replace(policy(false))
        assertFalse(ticket.isClaimedFor(key,leases.gate,entries,73L,consent))
        leases.gate.replace(policy(true))
        assertFalse(ticket.isClaimedFor(key,leases.gate,entries,73L,consent))
    }

    @Test fun failedWorkerRefreshConsumesNativeEvidenceAndCannotBeRetried()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        val consent=A0AndroidAutoConsent.Ticket(73L,11L)
        val entries=listOf(SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180))
        var refreshes=0
        val resolver=A0NativeEditionPreparation { _,_,_,current ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={ refreshes++; current() && false },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var ticket:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { _,_,_,evidence -> ticket=evidence; true })
        val admitted=checkNotNull(ticket)
        assertFalse(admitted.claim(key,leases.gate,entries,73L,consent) { true })
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.SOURCE_REFRESH_REJECTED,
            admitted.claimRefusal)
        assertEquals(1,refreshes)
        assertFalse(admitted.isCurrentFor(key,leases.gate,entries,73L,consent))
        assertFalse(admitted.claim(key,leases.gate,entries,73L,consent) { true })
        assertEquals(1,refreshes)
    }

    @Test fun cancellingWorkerRefreshRevokesNativeEvidenceAndCannotRetry()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        val consent=A0AndroidAutoConsent.Ticket(73L,11L)
        val entries=listOf(SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180))
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val resolver=A0NativeEditionPreparation { _,_,_,current ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={ entered.complete(Unit); release.await(); current() },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var ticket:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { _,_,_,evidence -> ticket=evidence; true })
        val admitted=checkNotNull(ticket)
        val pending=async { admitted.claim(key,leases.gate,entries,73L,consent) { true } }
        entered.await()
        pending.cancel()
        try { pending.await() } catch(_:CancellationException) { }
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.CANCELLED,
            admitted.claimRefusal)
        assertFalse(admitted.isCurrentFor(key,leases.gate,entries,73L,consent))
        assertFalse(admitted.claim(key,leases.gate,entries,73L,consent) { true })
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED,
            admitted.claimRefusal)
    }

    @Test fun adapterCannotClaimAdmissionWithoutQueueOrInvokeQueueTwice()=runBlocking {
        val leases=leases()
        val entry=SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180)
        val key="itunes:br:album:123"
        var calls=0
        suspend fun prepare(
            commit:suspend (A0NativeEditionQueueCommit)->Boolean,
        ):A0NativeEditionPreparation.Preview {
            val resolver=A0NativeEditionPreparation { _,_,_,_ ->
                A0NativeEditionPreparation.Observation(1,{true},leases.source) { _,_,_,queue ->
                    commit(queue)
                }
            }
            return checkNotNull(resolver.prepare(key,true,quality,{true},
                commitLease=leases.download,expectedDownloadGeneration=73L))
        }
        val fabricated=prepare { true }
        assertFalse(fabricated.submitBound { _,_,_,_ -> calls++; true })
        assertEquals(0,calls)
        val wrongCount=prepare { queue -> queue(emptyList()) }
        assertFalse(wrongCount.submitBound { _,_,_,_ -> calls++; true })
        assertEquals(0,calls)
        val double=prepare { queue ->
            assertTrue(queue(listOf(entry)))
            assertFalse(queue(listOf(entry)))
            false
        }
        assertTrue(double.submitBound { _,_,_,_ -> calls++; true })
        assertEquals(1,calls)
        val rejected=prepare { queue ->
            assertFalse(queue(listOf(entry)))
            assertFalse(queue(listOf(entry)))
            true
        }
        assertFalse(rejected.submitBound { _,_,_,_ -> calls++; false })
        assertEquals(2,calls)
    }

    @Test fun refusedQueueConsumesPreviewWithoutRetryOrSecondObservation()=runBlocking {
        val leases=leases()
        val entry=SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180)
        var observations=0
        var attempts=0
        val resolver=A0NativeEditionPreparation { _,_,_,isCurrent ->
            A0NativeEditionPreparation.Observation(1,{isCurrent()}) { downloadLease,_,queueCurrent,queue ->
                observations++
                leases.source.commitWith(downloadLease) {
                    queueCurrent() && queue(listOf(entry))
                }
            }
        }
        val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L))
        assertFalse(preview.submit { _,_,_ -> attempts++; false })
        assertFalse(preview.submit { _,_,_ -> attempts++; true })
        assertFalse(preview.revalidate())
        assertEquals(1,observations)
        assertEquals(1,attempts)
    }

    @Test fun simultaneousSubmissionsCannotCommitTheSamePreviewTwice()=runBlocking {
        val leases=leases()
        val entry=SoulseekBatchPlan.Entry("fixture-track","Fixture Artist - Fixture Song",null,180)
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var observations=0
        var commits=0
        val resolver=A0NativeEditionPreparation { _,_,_,isCurrent ->
            A0NativeEditionPreparation.Observation(1,{isCurrent()}) { downloadLease,_,queueCurrent,queue ->
                observations++
                entered.complete(Unit)
                release.await()
                leases.source.commitWith(downloadLease) {
                    queueCurrent() && queue(listOf(entry))
                }
            }
        }
        val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L))
        val first=async { preview.submit { _,_,_ -> commits++; true } }
        entered.await()
        val secondStarted=CompletableDeferred<Unit>()
        val second=async {
            secondStarted.complete(Unit)
            preview.submit { _,_,_ -> commits++; true }
        }
        secondStarted.await()
        release.complete(Unit)
        assertTrue(first.await())
        assertFalse(second.await())
        assertEquals(1,observations)
        assertEquals(1,commits)
    }

    @Test fun losingCurrentRouteDuringRefreshPreventsCommitAndCannotBeRestored()=runBlocking {
        val leases=leases()
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var current=true
        var commits=0
        val resolver=A0NativeEditionPreparation { _,_,_,isCurrent ->
            A0NativeEditionPreparation.Observation(1,{isCurrent()}) { downloadLease,_,queueCurrent,queue ->
                entered.complete(Unit)
                release.await()
                leases.source.commitWith(downloadLease) {
                    queueCurrent() && queue(emptyList())
                }
            }
        }
        val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{current},
            commitLease=leases.download,expectedDownloadGeneration=73L))
        val pending=async { preview.submit { _,_,_ -> commits++; true } }
        entered.await()
        current=false
        release.complete(Unit)
        assertFalse(pending.await())
        current=true
        assertFalse(preview.submit { _,_,_ -> commits++; true })
        assertFalse(preview.revalidate())
        assertEquals(0,commits)
    }

    @Test fun revokingEitherOriginalTicketBeforeSubmitNeverCallsTheQueue()=runBlocking {
        for(revokeSource in listOf(true,false)) {
            val leases=leases()
            var queued=0
            val resolver=A0NativeEditionPreparation { _,_,_,_ ->
                A0NativeEditionPreparation.Observation(1,{true}) { downloadLease,_,_,queue ->
                    leases.source.commitWith(downloadLease) { queue(emptyList()) }
                }
            }
            val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{true},
                commitLease=leases.download,expectedDownloadGeneration=9L))
            val sourceChoices=listOf(ProviderChoice(leases.sourceKey,!revokeSource,0))
            val downloadChoices=listOf(ProviderChoice(leases.downloadKey,revokeSource,0))
            leases.gate.replace(ProviderCapabilityPolicy(listOf(
                ProviderDescriptor(leases.sourceKey,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY),
                ProviderDescriptor(leases.downloadKey,setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY),
            ),mapOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to sourceChoices,
                ProviderCapability.DOWNLOAD to downloadChoices,
            )))
            assertFalse(preview.submit { _,_,_ -> queued++; true })
            assertEquals(0,queued)
            assertFalse(preview.revalidate())
        }
    }

    @Test fun permissionRevocationCancelsOnlyTheScopedReadAndNeverRestoresPreview()=runBlocking {
        val entered=CompletableDeferred<Unit>()
        val waiting=CompletableDeferred<Boolean>()
        var current=true
        var registered:Job?=null
        var registrations=0
        var releases=0
        val resolver=A0NativeEditionPreparation { _,_,_,_ ->
            A0NativeEditionPreparation.Observation(2, refresh = {
                entered.complete(Unit)
                waiting.await()
            })
        }
        val preview=checkNotNull(resolver.prepare("itunes:br:album:123",true,quality,{current},
            registerCancellation = { job ->
                registered=job
                registrations++
                { releases++; if(registered===job)registered=null }
            }))
        assertEquals(1,releases)
        val refresh=async {
            try { preview.revalidate() }catch(_:CancellationException) { false }
        }
        entered.await()
        current=false
        checkNotNull(registered).cancel(CancellationException("revoked"))
        assertFalse(refresh.await())
        current=true
        assertFalse(preview.revalidate())
        assertEquals(2,registrations)
        assertEquals(2,releases)
    }

    @Test fun concurrentWorkerClaimsCannotRunTwoProviderRefreshes()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        val consent=A0AndroidAutoConsent.Ticket(73L,11L)
        val entries=listOf(SoulseekBatchPlan.Entry(
            "fixture-track","Fixture Artist - Fixture Song",null,180))
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var refreshes=0
        val resolver=A0NativeEditionPreparation { _,_,_,_ ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={
                    refreshes++
                    entered.complete(Unit)
                    release.await()
                    true
                },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var ticket:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { _,_,_,evidence -> ticket=evidence; true })
        val admitted=checkNotNull(ticket)
        val first=async { admitted.claim(key,leases.gate,entries,73L,consent) { true } }
        entered.await()
        assertFalse(admitted.claim(key,leases.gate,entries,73L,consent) { true })
        release.complete(Unit)
        assertTrue(first.await())
        assertEquals(1,refreshes)
        assertTrue(admitted.isClaimedFor(key,leases.gate,entries,73L,consent))
    }

    @Test fun revokingProviderDuringWorkerRefreshPreventsTheClaim()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        val consent=A0AndroidAutoConsent.Ticket(73L,11L)
        val entries=listOf(SoulseekBatchPlan.Entry(
            "fixture-track","Fixture Artist - Fixture Song",null,180))
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        val resolver=A0NativeEditionPreparation { _,_,_,_ ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={ entered.complete(Unit); release.await(); true },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{true},
            commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var ticket:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { _,_,_,evidence -> ticket=evidence; true })
        val admitted=checkNotNull(ticket)
        val pending=async { admitted.claim(key,leases.gate,entries,73L,consent) { true } }
        entered.await()
        val descriptors=listOf(
            ProviderDescriptor(leases.sourceKey,setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY),
            ProviderDescriptor(leases.downloadKey,setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY),
        )
        leases.gate.replace(ProviderCapabilityPolicy(descriptors,mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(leases.sourceKey,false,0)),
            ProviderCapability.DOWNLOAD to listOf(ProviderChoice(leases.downloadKey,true,0)),
        )))
        release.complete(Unit)
        assertFalse(pending.await())
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.INVALID_TICKET,
            admitted.claimRefusal)
        assertFalse(admitted.isClaimedFor(key,leases.gate,entries,73L,consent))
    }

    @Test fun consentRevocationAndReenableDuringWorkerRefreshPreventsTheClaim()=runBlocking {
        val leases=leases()
        val key="itunes:br:album:123"
        val consent=A0AndroidAutoConsent.Ticket(11L,0L)
        val entries=listOf(SoulseekBatchPlan.Entry(
            "fixture-track","Fixture Artist - Fixture Song",null,180))
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var refreshes=0
        var activeConsent=consent
        val resolver=A0NativeEditionPreparation { _,_,_,_ ->
            A0NativeEditionPreparation.Observation(
                trackCount=1,refresh={true},evidenceLease=leases.source,
                workerRefresh={
                    refreshes++
                    entered.complete(Unit)
                    release.await()
                    true
                },
            ) { downloadLease,_,isCurrent,queue ->
                leases.source.commitWith(downloadLease) { isCurrent() && queue(entries) }
            }
        }
        val preview=checkNotNull(resolver.prepare(key,true,quality,{activeConsent==consent},
            commitLease=leases.download,expectedDownloadGeneration=73L,expectedConsent=consent))
        var ticket:A0NativeEditionPreparation.EvidenceTicket?=null
        assertTrue(preview.submitBound { _,_,_,evidence -> ticket=evidence; true })
        val admitted=checkNotNull(ticket)
        val pending=async {
            admitted.claim(key,leases.gate,entries,73L,consent) { activeConsent==consent }
        }
        entered.await()
        // Model the real consent revision/epoch fence: OFF then ON creates
        // a new snapshot; re-enabling must not revive the ticket captured
        // before either explicit settings action.
        activeConsent=A0AndroidAutoConsent.Ticket(12L,2L)
        activeConsent=A0AndroidAutoConsent.Ticket(13L,4L)
        release.complete(Unit)
        assertFalse(pending.await())
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.REQUEST_INVALIDATED,
            admitted.claimRefusal)
        assertFalse(admitted.isClaimedFor(key,leases.gate,entries,73L,consent))
        assertFalse(admitted.claim(key,leases.gate,entries,73L,consent) { activeConsent==consent })
        assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED,
            admitted.claimRefusal)
        assertEquals(1,refreshes)
    }

}
