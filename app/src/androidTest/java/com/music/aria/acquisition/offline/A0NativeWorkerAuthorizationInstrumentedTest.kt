package com.music.aria.acquisition.offline

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import com.music.aria.download.A1AndroidDownloadDestination
import com.music.aria.download.A2LocalAudioPublisher
import com.music.aria.download.A2SafDocumentDestination
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.A3AcquisitionPublicationCoordinator
import com.music.aria.download.A3AndroidAcquisitionLedger
import com.music.aria.download.A3PublicationCommitFailure
import com.music.aria.download.SoulseekBatchPlan
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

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

    private fun safFixture(rejectDeletes:Boolean,renameChangesId:Boolean=true,corruptOnRename:Boolean=false):SafFixture {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val app=instrumentation.targetContext
        val testContext=instrumentation.context
        val sourceDir=File(app.cacheDir,"aria-saf-fixture-source")
        check((sourceDir.isDirectory || sourceDir.mkdirs()) && sourceDir.canWrite()) {
            "Unable to create isolated SAF source directory: ${sourceDir.absolutePath}"
        }
        A2FixtureDocumentsProvider.reset(testContext,rejectDeletes,renameChangesId,corruptOnRename)
        A2FixtureDocumentsProvider.grantTreeTo(testContext,app.packageName)
        val tree=DocumentsContract.buildTreeDocumentUri(
            A2FixtureDocumentsProvider.AUTHORITY,"root")
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,"root")
        app.contentResolver.query(children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)?.close()
        return SafFixture(app.contentResolver,tree,sourceDir)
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


    @Test fun productionPublisherPersistsSafRenameAliasBeforeFailingClosed() {
            val app=InstrumentationRegistry.getInstrumentation().targetContext
            val fixture=safFixture(rejectDeletes=true,renameChangesId=true)
            val prefs=app.getSharedPreferences("bitchord_acquisition_jobs_v1",Context.MODE_PRIVATE)
            val id=UUID.randomUUID().toString()
            val source=File(fixture.cacheDir,"aria-saf-source-$id.wav")
            A3AndroidAcquisitionLedger.resetForTests()
            prefs.edit().clear().commit()
            try {
                assertTrue(A1AndroidDownloadDestination.select(app,fixture.tree))
                val journal=A3AndroidAcquisitionLedger.get(app)
                journal.create(id)
                listOf(
                    A3AcquisitionLedger.Phase.SEARCHING,
                    A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                    A3AcquisitionLedger.Phase.SELECTED,
                    A3AcquisitionLedger.Phase.TRANSFERRING,
                    A3AcquisitionLedger.Phase.STAGED,
                ).forEach { journal.advance(id,it) }
                val bytes=fixtureWav()
                source.writeBytes(bytes)
                try {
                    A3AndroidAcquisitionLedger.publishStaged(
                        app,id,source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes))
                    fail("Production publication must fail closed on a changed SAF identity")
                }catch(error:java.io.IOException) {
                    assertTrue(error.message.orEmpty().contains("changed"))
                }
                val publishing=journal.get(id)!!
                assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,publishing.phase)
                assertNotNull(publishing.pendingContentUri)
                assertEquals(1,publishing.destinationUriAliases.size)
                assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
                A3AndroidAcquisitionLedger.resetForTests()
                val recovered=A3AndroidAcquisitionLedger.get(app).get(id)!!
                assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
                assertEquals(publishing.pendingContentUri,recovered.contentUri)
                assertEquals(publishing.destinationUriAliases,recovered.destinationUriAliases)
                assertEquals(1,A2FixtureDocumentsProvider.visibleIds().size)
                try {
                    A2SafDocumentDestination.createPending(
                        fixture.resolver,fixture.tree,"Fixture Track.wav","audio/x-wav")
                    fail("A retained provider-visible document must block duplicate creation")
                }catch(_:java.io.IOException){}
            } finally {
                source.delete()
                A1AndroidDownloadDestination.reset(app)
                runCatching {
                    app.contentResolver.releasePersistableUriPermission(
                        fixture.tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                A3AndroidAcquisitionLedger.resetForTests()
                prefs.edit().clear().commit()
                app.deleteSharedPreferences("bitchord_acquisition_jobs_v1")
                A2FixtureDocumentsProvider.reset(false)
            }
        }


    @Test fun nestedSafPublicationReusesEditionFoldersAndRejectsDuplicate() {
        val fixture=safFixture(rejectDeletes=false,renameChangesId=false)
        val source=File(fixture.cacheDir,"aria-hierarchy-"+UUID.randomUUID()+".wav")
        val bytes=fixtureWav()
        val folders=listOf("Pop","K-Pop","ILLIT","EPs","SUPER REAL ME")
        source.writeBytes(bytes)
        fun publish(name:String)=A2LocalAudioPublisher.publish(
            source,name,bytes.size.toLong(),fixtureSha(bytes),
            object:A2LocalAudioPublisher.DestinationFactory {
                override fun createPending(name:String,mime:String):A2LocalAudioPublisher.PendingDestination =
                    A2SafDocumentDestination.createPending(fixture.resolver,fixture.tree,name,mime,folders)
            })
        try {
            val one=publish("02 - Magnetic.wav")
            val two=publish("01 - My World.wav")
            assertEquals(7,A2FixtureDocumentsProvider.creates())
            assertEquals(2,A2FixtureDocumentsProvider.renames())
            assertEquals((folders+listOf("02 - Magnetic.wav","01 - My World.wav")).toSet(),
                A2FixtureDocumentsProvider.visibleNames().toSet())
            assertArrayEquals(bytes,fixture.resolver.openInputStream(Uri.parse(one.contentUri))!!.use { it.readBytes() })
            assertArrayEquals(bytes,fixture.resolver.openInputStream(Uri.parse(two.contentUri))!!.use { it.readBytes() })
            try {
                publish("02 - Magnetic.wav")
                fail("Existing track must not be overwritten")
            }catch(_:java.io.IOException){}
            assertEquals(7,A2FixtureDocumentsProvider.creates())
        } finally {
            source.delete()
            A2FixtureDocumentsProvider.reset(false)
        }
    }

    @Test fun stableSafRollbackUsesDocumentsContractDeleteAfterRevocation() {
            val app=InstrumentationRegistry.getInstrumentation().targetContext
            val fixture=safFixture(rejectDeletes=false,renameChangesId=false)
            val prefs=app.getSharedPreferences("bitchord_acquisition_jobs_v1",Context.MODE_PRIVATE)
            val id=UUID.randomUUID().toString()
            val source=File(fixture.cacheDir,"aria-saf-source-$id.wav")
            A3AndroidAcquisitionLedger.resetForTests()
            prefs.edit().clear().commit()
            try {
                assertTrue(A1AndroidDownloadDestination.select(app,fixture.tree))
                val journal=A3AndroidAcquisitionLedger.get(app)
                journal.create(id)
                listOf(
                    A3AcquisitionLedger.Phase.SEARCHING,
                    A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                    A3AcquisitionLedger.Phase.SELECTED,
                    A3AcquisitionLedger.Phase.TRANSFERRING,
                    A3AcquisitionLedger.Phase.STAGED,
                ).forEach { journal.advance(id,it) }
                val bytes=fixtureWav()
                source.writeBytes(bytes)
                try {
                    A3AndroidAcquisitionLedger.publishStaged(
                        app,id,source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes),
                        commitGuard={ _ -> throw java.io.IOException("fixture account generation revoked") })
                    fail("Revocation after provider visibility must roll back the exact SAF item")
                }catch(_:A3PublicationCommitFailure.RolledBack){}
                assertTrue(A2FixtureDocumentsProvider.visibleNames().isEmpty())
                assertNull(journal.get(id)?.pendingContentUri)
                assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,journal.get(id)?.phase)
            } finally {
                source.delete()
                A1AndroidDownloadDestination.reset(app)
                runCatching {
                    app.contentResolver.releasePersistableUriPermission(
                        fixture.tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                A3AndroidAcquisitionLedger.resetForTests()
                prefs.edit().clear().commit()
                app.deleteSharedPreferences("bitchord_acquisition_jobs_v1")
                A2FixtureDocumentsProvider.reset(false)
            }
        }


    @Test fun stableSafPublicationIsReadBackBeforeAvailable() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val fixture=safFixture(rejectDeletes=false,renameChangesId=false)
        val prefs=app.getSharedPreferences("bitchord_acquisition_jobs_v1",Context.MODE_PRIVATE)
        val id=UUID.randomUUID().toString()
        val source=File(fixture.cacheDir,"aria-saf-source-$id.wav")
        A3AndroidAcquisitionLedger.resetForTests()
        prefs.edit().clear().commit()
        try {
            assertTrue(A1AndroidDownloadDestination.select(app,fixture.tree))
            val journal=A3AndroidAcquisitionLedger.get(app)
            journal.create(id)
            listOf(
                A3AcquisitionLedger.Phase.SEARCHING,
                A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                A3AcquisitionLedger.Phase.SELECTED,
                A3AcquisitionLedger.Phase.TRANSFERRING,
                A3AcquisitionLedger.Phase.STAGED,
            ).forEach { journal.advance(id,it) }
            val bytes=fixtureWav()
            source.writeBytes(bytes)
            val published=A3AndroidAcquisitionLedger.publishStaged(
                app,id,source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes))
            val available=journal.get(id)!!
            assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,available.phase)
            assertEquals(published.contentUri,available.contentUri)
            assertEquals(bytes.size.toLong(),available.byteCount)
            assertTrue(journal.matchesPublishedBytes(
                id,published.contentUri,published.byteCount,published.sha256Hex))
            assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())
        } finally {
            source.delete()
            A1AndroidDownloadDestination.reset(app)
            runCatching {
                app.contentResolver.releasePersistableUriPermission(
                    fixture.tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            A3AndroidAcquisitionLedger.resetForTests()
            prefs.edit().clear().commit()
            app.deleteSharedPreferences("bitchord_acquisition_jobs_v1")
            A2FixtureDocumentsProvider.reset(false)
        }
    }

    @Test fun corruptSafPublicationIsReconciledInsteadOfAvailable() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val fixture=safFixture(
            rejectDeletes=true,renameChangesId=false,corruptOnRename=true)
        val prefs=app.getSharedPreferences("bitchord_acquisition_jobs_v1",Context.MODE_PRIVATE)
        val id=UUID.randomUUID().toString()
        val source=File(fixture.cacheDir,"aria-saf-source-$id.wav")
        A3AndroidAcquisitionLedger.resetForTests()
        prefs.edit().clear().commit()
        try {
            assertTrue(A1AndroidDownloadDestination.select(app,fixture.tree))
            val journal=A3AndroidAcquisitionLedger.get(app)
            journal.create(id)
            listOf(
                A3AcquisitionLedger.Phase.SEARCHING,
                A3AcquisitionLedger.Phase.AWAITING_SELECTION,
                A3AcquisitionLedger.Phase.SELECTED,
                A3AcquisitionLedger.Phase.TRANSFERRING,
                A3AcquisitionLedger.Phase.STAGED,
            ).forEach { journal.advance(id,it) }
            val bytes=fixtureWav()
            source.writeBytes(bytes)
            try {
                A3AndroidAcquisitionLedger.publishStaged(
                    app,id,source,"Fixture Track.wav",bytes.size.toLong(),fixtureSha(bytes))
                fail("A destination whose readback differs from the receipt cannot become AVAILABLE")
            }catch(error:A3PublicationCommitFailure.ReconciliationRequired) {
                assertNotNull(error.publishedContentUri)
                assertTrue(error.cause?.message.orEmpty().contains("readback"))
            }
            val quarantined=journal.get(id)!!
            assertEquals(A3AcquisitionLedger.Phase.RECONCILE,quarantined.phase)
            assertNotNull(quarantined.contentUri)
            assertNull(quarantined.pendingContentUri)
            assertEquals(listOf("Fixture Track.wav"),A2FixtureDocumentsProvider.visibleNames())

            A3AndroidAcquisitionLedger.resetForTests()
            val recovered=A3AndroidAcquisitionLedger.get(app).get(id)!!
            assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
            assertEquals(quarantined.contentUri,recovered.contentUri)
            assertEquals(0,A3AndroidAcquisitionLedger.get(app).interruptActiveOnColdStart())
        } finally {
            source.delete()
            A1AndroidDownloadDestination.reset(app)
            runCatching {
                app.contentResolver.releasePersistableUriPermission(
                    fixture.tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            A3AndroidAcquisitionLedger.resetForTests()
            prefs.edit().clear().commit()
            app.deleteSharedPreferences("bitchord_acquisition_jobs_v1")
            A2FixtureDocumentsProvider.reset(false)
        }
    }

}
