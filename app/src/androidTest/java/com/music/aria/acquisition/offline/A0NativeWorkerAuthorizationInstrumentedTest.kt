package com.music.aria.acquisition.offline

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.security.MessageDigest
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
import com.music.aria.download.A2SafDocumentDestination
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

    private data class SafFixture(
        val resolver:android.content.ContentResolver,
        val tree:Uri,
        val cacheDir:File,
    )

    private fun safFixture(rejectDeletes:Boolean):SafFixture {
        val testContext=InstrumentationRegistry.getInstrumentation().context
        // getDir creates a dedicated app-private fixture directory reliably;
        // instrumentation cacheDir may be absent on a fresh API 34 emulator.
        val cacheDir=testContext.getDir("aria-saf-fixture",
            android.content.Context.MODE_PRIVATE)
        check(cacheDir.isDirectory && cacheDir.canWrite()) {
            "Unable to create isolated SAF fixture directory: ${cacheDir.absolutePath}"
        }
        A2FixtureDocumentsProvider.reset(rejectDeletes)
        return SafFixture(testContext.contentResolver,
            DocumentsContract.buildTreeDocumentUri(
                A2FixtureDocumentsProvider.AUTHORITY,"root"),
            cacheDir)
    }

    private fun fixtureWav():ByteArray=ByteArray(128).also {
        "RIFF".toByteArray().copyInto(it,0)
        "WAVE".toByteArray().copyInto(it,8)
        "fmt ".toByteArray().copyInto(it,12)
    }

    private fun fixtureSha(bytes:ByteArray):String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun readySafJournal(
        store:A3AcquisitionLedger.Store,id:String,
    ):A3AcquisitionLedger {
        val ledger=A3AcquisitionLedger(store)
        ledger.create(id)
        for(phase in listOf(
            A3AcquisitionLedger.Phase.SEARCHING,
            A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,
            A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,
        ))ledger.advance(id,phase)
        ledger.advance(id,A3AcquisitionLedger.Phase.PUBLISHING)
        return ledger
    }

    @Test fun safRenameChangingUriWithFailedDeleteRecoversBothIdentitiesAndBlocksDuplicate() {
        val fixture=safFixture(rejectDeletes=true)
        val store=object:A3AcquisitionLedger.Store {
            var raw:String?=null
            override fun read():String?=raw
            override fun commit(raw:String):Boolean { this.raw=raw;return true }
        }
        val id="b8e39a2c-8bbd-458d-b62e-c1ae490dad3f"
        val ledger=readySafJournal(store,id)
        val bytes=fixtureWav()
        val source=File(fixture.cacheDir,
            "aria-saf-source-${UUID.randomUUID()}.wav")
        source.writeBytes(bytes)
        val reserved=mutableListOf<String>()
        val aliases=mutableListOf<Pair<String,String>>()
        val factory=object:A2LocalAudioPublisher.DestinationFactory {
            override fun createPending(name:String,mime:String):A2LocalAudioPublisher.PendingDestination =
                A2SafDocumentDestination.createPending(fixture.resolver,fixture.tree,name,mime)
        }
        try {
            A2LocalAudioPublisher.publish(
                source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes),factory,
                onDestinationReserved={uri->
                    reserved+=uri
                    ledger.reserveDestination(id,uri)
                },
                onDestinationIdentityChanged={before,after->
                    aliases+=before to after
                    ledger.recordDestinationUriAlias(id,before,after)
                },
                onDestinationAborted={uri->ledger.clearDestinationReservation(id,uri)},
            )
            fail("Changed SAF identity must never be accepted as AVAILABLE")
        }catch(error:java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("changed"))
        } finally {
            source.delete()
        }
        assertEquals(1,A2FixtureDocumentsProvider.creates())
        assertEquals(1,A2FixtureDocumentsProvider.renames())
        assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
        assertEquals(1,A2FixtureDocumentsProvider.visibleIds().size)
        assertEquals(1,reserved.size)
        assertEquals(1,aliases.size)
        assertEquals(reserved.single(),aliases.single().first)
        assertTrue(aliases.single().second.endsWith("/document/renamed-1"))

        // New process: preserve both the invalidated temporary URI and the
        // provider-returned renamed URI. No automatic retry is permitted.
        val restarted=A3AcquisitionLedger(store)
        assertEquals(1,restarted.interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id)!!
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertEquals(reserved.single(),recovered.contentUri)
        assertEquals(listOf(aliases.single().second),recovered.destinationUriAliases)
        try {
            restarted.retry(id)
            fail("Uncertain SAF rename must never retransfer")
        }catch(_:IllegalStateException){}
        try {
            A2SafDocumentDestination.createPending(
                fixture.resolver,fixture.tree,"Fixture Track.wav","audio/x-wav")
            fail("Existing renamed document must prevent a duplicate")
        }catch(_:java.io.IOException){}
        assertEquals(1,A2FixtureDocumentsProvider.creates())
        assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
    }

    @Test fun safRenameIdentityRecordedFailureStillLeavesOriginalFenceAndNoDuplicate() {
        val fixture=safFixture(rejectDeletes=true)
        var refuseAliasCommit=false
        val store=object:A3AcquisitionLedger.Store {
            var raw:String?=null
            override fun read():String?=raw
            override fun commit(raw:String):Boolean {
                if(refuseAliasCommit)return false
                this.raw=raw
                return true
            }
        }
        val id="c8e39a2c-8bbd-458d-b62e-c1ae490dad3f"
        val ledger=readySafJournal(store,id)
        val bytes=fixtureWav()
        val source=File(fixture.cacheDir,
            "aria-saf-source-${UUID.randomUUID()}.wav")
        source.writeBytes(bytes)
        val factory=object:A2LocalAudioPublisher.DestinationFactory {
            override fun createPending(name:String,mime:String):A2LocalAudioPublisher.PendingDestination =
                A2SafDocumentDestination.createPending(fixture.resolver,fixture.tree,name,mime)
        }
        try {
            A2LocalAudioPublisher.publish(
                source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes),factory,
                onDestinationReserved={ledger.reserveDestination(id,it)},
                onDestinationIdentityChanged={before,after->
                    refuseAliasCommit=true
                    ledger.recordDestinationUriAlias(id,before,after)
                },
                onDestinationAborted={ledger.clearDestinationReservation(id,it)},
            )
            fail("Alias journal failure after rename must fail closed")
        }catch(_:java.io.IOException){} finally {
            source.delete()
            refuseAliasCommit=false
        }
        assertEquals(1,A2FixtureDocumentsProvider.creates())
        assertEquals(1,A2FixtureDocumentsProvider.renames())
        assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
        val restarted=A3AcquisitionLedger(store)
        assertEquals(1,restarted.interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id)!!
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertNotNull(recovered.contentUri)
        assertTrue(recovered.destinationUriAliases.isEmpty())
        try {
            restarted.retry(id)
            fail("Original pre-rename reservation must still block retry")
        }catch(_:IllegalStateException){}
        try {
            A2SafDocumentDestination.createPending(
                fixture.resolver,fixture.tree,"Fixture Track.wav","audio/x-wav")
            fail("Provider-visible renamed document must prevent duplicate creation")
        }catch(_:java.io.IOException){}
        assertEquals(1,A2FixtureDocumentsProvider.creates())
        assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
    }

}
