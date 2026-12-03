package com.music.aria.acquisition.offline

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import com.music.aria.acquisition.a0.A0AndroidAutoAcquisitionEngine
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.acquisition.a0.A0NativeEditionPreparation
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
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Real Android SharedPreferences and the real worker entrypoint.
 * A private preference namespace prevents these tests from modifying the
 * user's actual consent. The worker must refuse before destination, vault,
 * ledger or any external network access. No peer or media fixture is needed.
 */
@RunWith(AndroidJUnit4::class)
class A0NativeWorkerAuthorizationInstrumentedTest {
    private fun withIsolatedConsent(block:(Context)->Unit) {
        val target=InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedName="aria-test-consent-"+UUID.randomUUID().toString()
        val isolated=object:ContextWrapper(target) {
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
                assertEquals("Worker reached a different preference before consent",
                    "bitchord_soulseek_auto_v1",name)
                return target.getSharedPreferences(isolatedName,mode)
            }
        }
        try { block(isolated) } finally { target.deleteSharedPreferences(isolatedName) }
    }

    private fun assertRefused(
        context:Context,ticket:A0AndroidAutoConsent.Ticket?,
        entries:List<SoulseekBatchPlan.Entry> = listOf(SoulseekBatchPlan.Entry(
            "fixture-track","Fixture Artist - Fixture Song","Fixture Album",180)),
        sourceBrowseId:String?=null,
    ) {
        var refusals=0
        var released=0
        var searching=0
        var transferring=0
        val report=A0AndroidAutoAcquisitionEngine.run(
            context,entries,A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
            userRequested=true,isCancelled={false},
            admittedGeneration=0L,admittedConsent=ticket,
            sourceBrowseId=sourceBrowseId,
            onPreReservationRefused={refusals++},
            onUnusedReservationReleased={released++},
            onSlotSearching={searching++},
            onSlotTransferring={transferring++},
        )
        assertEquals(1,refusals)
        assertEquals(0,released)
        assertEquals(0,searching)
        assertEquals(0,transferring)
        assertEquals(0,report.searches)
        assertEquals(0,report.batch.attempts)
        assertEquals(0,report.batch.published)
    }

    @Test fun workerCannotUseAnAbsentConsentTicketEvenWhenEnabled() =
        withIsolatedConsent { context ->
            assertTrue(A0AndroidAutoConsent.enabled(context))
            assertNotNull(A0AndroidAutoConsent.capture(context))
            assertRefused(context,null)
        }

    @Test fun validConsentDoesNotPermitMalformedBatchOrNativeRouteWithoutProof() =
        withIsolatedConsent { context ->
            val ticket=checkNotNull(A0AndroidAutoConsent.capture(context))
            assertRefused(context,ticket,emptyList())
            val legacy=SoulseekBatchPlan.Entry(
                "fixture-track","Fixture Artist - Fixture Song","Fixture Album",180)
            assertRefused(context,ticket,listOf(legacy,legacy))
            assertRefused(context,ticket,listOf(legacy.copy(query="Fixture Song")))
            assertRefused(context,ticket,listOf(legacy),"itunes:br:album:123")
            val intent=A0CanonicalAcquisitionIntent.confirmedCatalog(
                title="Fixture Song",
                ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                    recordingMbid="11111111-1111-4111-8111-111111111111",
                    releaseMbid="22222222-2222-4222-8222-222222222222",
                    releaseGroupMbid="33333333-3333-4333-8333-333333333333",
                ),
                artistCredits=listOf("Fixture Artist"),
                requestedAlbum="Fixture Album",
                strictExactRelease=true,
                expectedDurationSeconds=180,
            )
            val prepared=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
                "44444444-4444-4444-8444-444444444444",
                "Fixture Artist - Fixture Song",intent,mediumNumber=1,trackNumber=1)
            val canonical=checkNotNull(SoulseekBatchPlan.fromPrepared(prepared))
            assertRefused(context,ticket,listOf(canonical),"itunes:br:album:123")
        }

    @Test fun disabledThenReenabledConsentCannotReviveQueuedWorker() =
        withIsolatedConsent { context ->
            val old=checkNotNull(A0AndroidAutoConsent.capture(context))
            assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,false))
            assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,true))
            assertTrue(A0AndroidAutoConsent.enabled(context))
            assertFalse(A0AndroidAutoConsent.isCurrent(context,old))
            assertRefused(context,old)
        }

    @Test fun consentOffOnDuringWorkerRefreshCannotClaimOldTicket() =
        withIsolatedConsent { context ->
            runBlocking {
                val consent=checkNotNull(A0AndroidAutoConsent.capture(context))
                assertTrue(A0AndroidAutoConsent.isCurrent(context,consent))
                val sourceKey=ProviderKey("itunes")
                val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
                    listOf(ProviderDescriptor(sourceKey,
                        setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY)),
                    mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to
                        listOf(ProviderChoice(sourceKey,true,0))),
                ))
                val lease=checkNotNull(ProviderReadLease.acquire(gate,listOf(
                    ProviderCapability.EDITORIAL_DISCOGRAPHY to sourceKey)))
                val entries=listOf(SoulseekBatchPlan.Entry(
                    "fixture-track","Fixture Artist - Fixture Song",null,180))
                val entered=CompletableDeferred<Unit>()
                val release=CompletableDeferred<Unit>()
                var refreshes=0
                var sourceReleases=0
                val evidence=A0NativeEditionPreparation.EvidenceTicket(
                    "itunes:br:album:123",lease,entries,73L,consent,
                    workerRefresh={
                        refreshes++
                        entered.complete(Unit)
                        release.await()
                        true
                    },
                    revokeSource={sourceReleases++},
                )
                val pending=async {
                    evidence.claim("itunes:br:album:123",gate,entries,73L,consent) {
                        A0AndroidAutoConsent.isCurrent(context,consent)
                    }
                }
                entered.await()
                assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,false))
                assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,true))
                assertTrue(A0AndroidAutoConsent.enabled(context))
                release.complete(Unit)
                assertFalse(pending.await())
                assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.REQUEST_INVALIDATED,
                    evidence.claimRefusal)
                assertFalse(evidence.isClaimedFor("itunes:br:album:123",gate,entries,73L,consent))
                assertEquals(1,sourceReleases)
                assertFalse(evidence.claim("itunes:br:album:123",gate,entries,73L,consent) {
                    A0AndroidAutoConsent.isCurrent(context,consent)
                })
                assertEquals(A0NativeEditionPreparation.EvidenceTicket.ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED,
                    evidence.claimRefusal)
                assertEquals(1,refreshes)
                assertEquals(1,sourceReleases)
            }
        }

}
