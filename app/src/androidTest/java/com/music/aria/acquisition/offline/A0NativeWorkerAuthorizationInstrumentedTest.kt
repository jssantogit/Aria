package com.music.aria.acquisition.offline

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.acquisition.a0.A0AndroidAutoAcquisitionEngine
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.A3AcquisitionPublicationCoordinator
import com.music.aria.download.A2LocalAudioPublisher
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


    @Test fun pendingDestinationIdentitySurvivesAndroidJournalRestartBeforeAvailableCommit() {
        val target=InstrumentationRegistry.getInstrumentation().targetContext
        val name="aria-test-a3-crash-"+UUID.randomUUID()
        val prefs=target.getSharedPreferences(name,Context.MODE_PRIVATE)
        val store=object:A3AcquisitionLedger.Store {
            override fun read():String?=prefs.getString("jobs",null)
            override fun commit(raw:String):Boolean =
                prefs.edit().putString("jobs",raw).commit()
        }
        val id="a8e39a2c-8bbd-458d-b62e-c1ae490dad3f"
        val uri="content://media/external/audio/media/android-crash-fixture"
        try {
            val beforeCrash=A3AcquisitionLedger(store)
            beforeCrash.create(id)
            for(phase in listOf(
                A3AcquisitionLedger.Phase.SEARCHING,
                A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                A3AcquisitionLedger.Phase.SELECTED,
                A3AcquisitionLedger.Phase.TRANSFERRING,
                A3AcquisitionLedger.Phase.STAGED,
            )) beforeCrash.advance(id,phase)

            var publicationAttempts=0
            val coordinator=A3AcquisitionPublicationCoordinator(beforeCrash) {
                false // Simulate provider deletion failing after account revocation.
            }
            try {
                coordinator.publish(id,publishAlreadyStaged={
                    publicationAttempts++
                    beforeCrash.reserveDestination(id,uri)
                    A2LocalAudioPublisher.Published(
                        uri,4096L,"a".repeat(64),"audio/flac")
                },commitGuard={
                    throw java.io.IOException(
                        "fixture account generation revoked after provider visibility")
                })
                fail("Revoked publication cannot commit AVAILABLE")
            }catch(error:com.music.aria.download.A3PublicationCommitFailure.ReconciliationRequired) {
                assertEquals(uri,error.publishedContentUri)
            }
            assertEquals(1,publicationAttempts)

            // Re-open the real SharedPreferences-backed journal as a new
            // process would. RECONCILE owns the exact URI and cannot retry.
            val afterRestart=A3AcquisitionLedger(store)
            val recovered=afterRestart.get(id)!!
            assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
            assertEquals(uri,recovered.contentUri)
            assertNull(recovered.pendingContentUri)
            try {
                afterRestart.retry(id)
                fail("Revocation plus uncertain rollback must not retransfer")
            }catch(_:IllegalStateException){}
            assertEquals(1,publicationAttempts)
            assertEquals(uri,A3AcquisitionLedger(store).get(id)?.contentUri)
        } finally {
            prefs.edit().clear().commit()
            target.deleteSharedPreferences(name)
        }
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
}
