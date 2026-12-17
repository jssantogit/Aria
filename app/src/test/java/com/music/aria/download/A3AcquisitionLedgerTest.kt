package com.music.aria.download

import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.acquisition.a0.A0SoulseekQualityProfiles
import com.music.aria.data.settings.DownloadQualityProfile
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class A3AcquisitionLedgerTest {
    private class MemoryStore(var data:String?=null):A3AcquisitionLedger.Store {
        var refuseWrites=false
        override fun read():String?=data
        override fun commit(raw:String):Boolean {
            if(refuseWrites)return false
            data=raw;return true
        }
    }
    private val id1="a8e39a2c-8bbd-458d-b62e-c1ae490dad3f"
    private val id2="10e39a2c-8bbd-458d-b62e-c1ae490dad3f"

    private fun ready(j:A3AcquisitionLedger,id:String) {
        j.create(id)
        j.advance(id,A3AcquisitionLedger.Phase.SEARCHING)
        j.advance(id,A3AcquisitionLedger.Phase.AWAITING_SELECTION)
        j.advance(id,A3AcquisitionLedger.Phase.SELECTED)
        j.advance(id,A3AcquisitionLedger.Phase.TRANSFERRING)
        j.advance(id,A3AcquisitionLedger.Phase.STAGED)
        j.advance(id,A3AcquisitionLedger.Phase.PUBLISHING)
    }

    @Test fun nativeCatalogReceiptSurvivesRestartWithoutMusicBrainzIdentity() {
        val store=MemoryStore()
        val journal=A3AcquisitionLedger(store)
        val target=A3AcquisitionLedger.NativeTarget("apple_music_web:br:album:101",
            "apple_music_web:br:song:801",1,2)
        val slot=A3AcquisitionLedger.AutomaticSlot(id1,target.recordingIdentity,
            "Fixture Artist - Second","Fixture Album",nativeTarget=target)
        journal.reserveAutomaticBatch(listOf(slot))
        assertNotNull(journal.get(id1)?.nativeRequestDigest)
        assertNull(journal.get(id1)?.canonicalRequestDigest)
        assertFalse(checkNotNull(store.data).contains(target.slotKey))
        assertNull(journal.publishedNativeRequest(target))
        listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,A3AcquisitionLedger.Phase.PUBLISHING).forEach {
            journal.advance(id1,it)
        }
        journal.available(id1,"content://media/external/audio/media/52",128,"a".repeat(64))
        val restarted=A3AcquisitionLedger(store)
        assertEquals(id1,restarted.publishedNativeRequest(target)?.id)
        assertNull(restarted.publishedNativeRequest(A3AcquisitionLedger.NativeTarget(
            target.albumKey,target.slotKey,1,1)))
        assertNull(restarted.publishedNativeRequest(A3AcquisitionLedger.NativeTarget(
            "apple_music_web:br:album:102",target.slotKey,1,2)))
        assertFalse(restarted.matchesPublishedRecording(id1,"11111111-1111-4111-8111-111111111111"))
        // The receipt remains provenance, not proof that a playable asset is
        // still indexed and readable. Android's current-library preflight owns
        // that decision; do not erase this history row to permit retry.
        restarted.reserveAutomaticBatch(listOf(slot.copy(id=id2)))
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,restarted.get(id1)?.phase)
        assertNotNull(restarted.get(id2))
    }

    @Test fun nativeTargetCannotMixStorefrontsOrInventMusicBrainzIdentity() {
        try {
            A3AcquisitionLedger.NativeTarget("apple_music_web:br:album:101",
                "apple_music_web:us:song:801",1,2)
            fail("mixed storefront")
        } catch(_:IllegalArgumentException) {}
        val journal=A3AcquisitionLedger(MemoryStore())
        val target=A3AcquisitionLedger.NativeTarget("apple_music_web:br:album:101",
            "apple_music_web:br:song:801",1,2)
        try {
            journal.reserveAutomaticBatch(listOf(A3AcquisitionLedger.AutomaticSlot(id1,
                "11111111-1111-4111-8111-111111111111","Fixture Artist - Second",
                "Fixture Album",nativeTarget=target)))
            fail("different recording identity")
        } catch(_:IllegalArgumentException) {}
        assertTrue(journal.all().isEmpty())
    }

    @Test fun durableStateSurvivesRecreationAndOnlyCompletePublicationHasUri() {
        val store=MemoryStore()
        val journal=A3AcquisitionLedger(store)
        ready(journal,id1)
        val pending=A3AcquisitionLedger(store).get(id1)!!
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,pending.phase)
        assertNull(pending.contentUri)
        journal.available(id1,"content://media/external/audio/media/52",128)
        val saved=A3AcquisitionLedger(store).get(id1)!!
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,saved.phase)
        assertEquals("content://media/external/audio/media/52",saved.contentUri)
        assertEquals(128L,saved.byteCount)
    }

    @Test fun restartNeverPretendsToResumeSocketOrIncompletePublication() {
        val store=MemoryStore();val j=A3AcquisitionLedger(store)
        j.create(id1)
        j.advance(id1,A3AcquisitionLedger.Phase.SEARCHING)
        j.create(id2)
        j.advance(id2,A3AcquisitionLedger.Phase.SEARCHING)
        j.advance(id2,A3AcquisitionLedger.Phase.AWAITING_SELECTION)
        j.advance(id2,A3AcquisitionLedger.Phase.SELECTED)
        j.advance(id2,A3AcquisitionLedger.Phase.TRANSFERRING)
        assertEquals(2,A3AcquisitionLedger(store).interruptActiveOnColdStart())
        val again=A3AcquisitionLedger(store)
        assertEquals(A3AcquisitionLedger.Phase.INTERRUPTED,again.get(id1)?.phase)
        assertEquals(A3AcquisitionLedger.Phase.INTERRUPTED,again.get(id2)?.phase)
        assertNull(again.get(id2)?.contentUri)
        assertEquals(0,again.interruptActiveOnColdStart())
        again.retry(id2)
        assertEquals(A3AcquisitionLedger.Phase.SEARCHING,again.get(id2)?.phase)
    }

    @Test fun cannotJumpToAvailableWithoutRequiredTransferPhases() {
        val j=A3AcquisitionLedger(MemoryStore())
        j.create(id1)
        try {
            j.available(id1,"content://media/external/audio/media/52",128)
            fail("No completion without transfer")
        }catch(_:IllegalStateException){}
        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,j.get(id1)?.phase)
    }

    @Test fun invalidUriZeroBytesAndDuplicateClaimFailClosed() {
        val j=A3AcquisitionLedger(MemoryStore())
        ready(j,id1)
        for(uri in listOf("file:///tmp/a.wav","https://server/file","content://","content://bad auth/a")) {
            try { j.available(id1,uri,128);fail("must reject $uri") }
            catch(_:IllegalArgumentException){}
        }
        try { j.available(id1,"content://media/external/audio/media/52",0);fail("zero bytes") }
        catch(_:IllegalArgumentException){}
        j.available(id1,"content://media/external/audio/media/52",128)
        ready(j,id2)
        try {j.available(id2,"content://media/external/audio/media/52",128);fail("duplicate URI")}
        catch(_:IllegalStateException){}
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,j.get(id2)?.phase)
    }

    @Test fun highResolutionReceiptLargerThan64MiBIsAcceptedUpToShared256MiBLimit() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        ready(ledger,id1)
        val large=128L*1024L*1024L
        ledger.available(id1,"content://media/external/audio/media/128",large)
        assertEquals(large,ledger.get(id1)?.byteCount)
        ready(ledger,id2)
        try {
            ledger.available(id2,"content://media/external/audio/media/256",
                com.music.aria.acquisition.a0.A0ObservedTransferLimits.MAX_AUDIO_BYTES+1)
            fail("Must reject over-limit audio")
        }catch(_:IllegalArgumentException) {}
        assertEquals(A3AcquisitionLedger.Phase.PUBLISHING,ledger.get(id2)?.phase)
    }

    @Test fun orphanedPublishedUriSurvivesRestartAndCannotRetryAutomatically() {
        val store=MemoryStore()
        val journal=A3AcquisitionLedger(store)
        ready(journal,id1)
        val uri="content://media/external/audio/media/orphan"
        journal.reconcile(id1,uri,1024)
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,journal.get(id1)?.phase)
        assertEquals(0,A3AcquisitionLedger(store).interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id1)!!
        assertEquals(uri,recovered.contentUri)
        assertEquals(1024L,recovered.byteCount)
        try {journal.retry(id1);fail("Must not retry uncertain publication")}
        catch(_:IllegalStateException) {}
    }


    @Test fun processDeathAfterProviderVisibilityRecoversExactReservedDestination() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        ready(ledger,id1)
        val uri="content://media/external/audio/media/crash-window"
        ledger.reserveDestination(id1,uri)
        // Simulate the provider having made this exact row visible, followed
        // by process death before A3.available() can commit the URI.
        val providerVisible=true
        assertTrue(providerVisible)
        val restarted=A3AcquisitionLedger(store)
        assertEquals(1,restarted.interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id1)!!
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertEquals(uri,recovered.contentUri)
        assertNull(recovered.byteCount)
        assertNull(recovered.pendingContentUri)
        assertEquals(0,A3AcquisitionLedger(store).interruptActiveOnColdStart())
        try {
            restarted.retry(id1)
            fail("A provider-visible interrupted destination must never retry")
        }catch(_:IllegalStateException){}
    }

    @Test fun destinationReservationRejectsDuplicateUriAcrossDifferentJobs() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        ready(ledger,id1)
        ready(ledger,id2)
        val uri="content://media/external/audio/media/reserved-once"
        ledger.reserveDestination(id1,uri)
        try {
            ledger.reserveDestination(id2,uri)
            fail("A destination URI cannot be reserved by two acquisitions")
        }catch(_:IllegalStateException){}
        assertEquals(uri,ledger.get(id1)?.pendingContentUri)
        assertNull(ledger.get(id2)?.pendingContentUri)
    }


    @Test fun reservedDestinationCannotBeDroppedByFailureOrCancellationTransition() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        ready(ledger,id1)
        val uri="content://media/external/audio/media/must-remain-fenced"
        ledger.reserveDestination(id1,uri)
        for(target in listOf(A3AcquisitionLedger.Phase.FAILED,A3AcquisitionLedger.Phase.CANCELLED)) {
            try {
                ledger.advance(id1,target)
                fail("A reserved provider destination cannot be forgotten")
            }catch(_:IllegalStateException){}
        }
        assertEquals(uri,ledger.get(id1)?.pendingContentUri)
    }

    @Test fun failedDestinationReservationCommitNeverAdvancesToProviderPublish() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        ready(ledger,id1)
        store.refuseWrites=true
        try {
            ledger.reserveDestination(id1,"content://media/external/audio/media/no-commit")
            fail("Durable reservation failure must stop A2 before publish")
        }catch(_:IOException){}
        assertNull(ledger.get(id1)?.pendingContentUri)
        assertNull(A3AcquisitionLedger(store).get(id1)?.pendingContentUri)
    }

    @Test fun failedDiskCommitLeavesInMemoryAndPersistedStateUnchanged() {
        val store=MemoryStore()
        val j=A3AcquisitionLedger(store)
        j.create(id1)
        store.refuseWrites=true
        try{j.advance(id1,A3AcquisitionLedger.Phase.SEARCHING);fail("disk commit failed")}
        catch(_:IOException){}
        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,j.get(id1)?.phase)
        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,A3AcquisitionLedger(store).get(id1)?.phase)
    }

    @Test fun corruptedJournalFailsClosedInsteadOfWipingHistory() {
        val store=MemoryStore("{bad json")
        try{A3AcquisitionLedger(store);fail("Corruption cannot mean empty downloads")}
        catch(_:IOException){}
        assertEquals("{bad json",store.data)
    }

    @Test fun manyAlbumsCannotExhaustJournalAfterOnly128Tracks() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        repeat(160) { index ->
            val next=java.util.UUID.nameUUIDFromBytes(
                "auto-album-track-$index".toByteArray()).toString()
            ledger.create(next)
        }
        assertEquals(160,ledger.all().size)
        assertEquals(160,A3AcquisitionLedger(store).all().size)
    }

    @Test fun noRawPeerFileOrSearchFieldsAreWritten() {
        val store=MemoryStore()
        val j=A3AcquisitionLedger(store)
        j.create(id1)
        j.advance(id1,A3AcquisitionLedger.Phase.SEARCHING)
        val raw=store.data!!
        assertFalse(raw.contains("peer",true))
        assertFalse(raw.contains("filename",true))
        assertFalse(raw.contains("searchQuery",true))
    }

    @Test fun completedItemsStayAvailableAcrossRecoveryAndCannotAutoRetry() {
        val store=MemoryStore();val j=A3AcquisitionLedger(store)
        ready(j,id1)
        j.available(id1,"content://media/external/audio/media/52",128)
        assertEquals(0,A3AcquisitionLedger(store).interruptActiveOnColdStart())
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,A3AcquisitionLedger(store).get(id1)?.phase)
        try{j.retry(id1);fail("don't retry saved file")}catch(_:IllegalStateException){}
    }

    @Test fun changedSafDocumentUriSurvivesRestartAsUncertainAliasAndBlocksRetry() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        ready(ledger,id1)
        val temporary="content://saf.test/tree/root/document/temp-1"
        val renamed="content://saf.test/tree/root/document/renamed-2"
        ledger.reserveDestination(id1,temporary)
        ledger.recordDestinationUriAlias(id1,temporary,renamed)

        val restarted=A3AcquisitionLedger(store)
        assertEquals(1,restarted.interruptActiveOnColdStart())
        val recovered=A3AcquisitionLedger(store).get(id1)!!
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertEquals(temporary,recovered.contentUri)
        assertEquals(listOf(renamed),recovered.destinationUriAliases)
        assertNull(recovered.pendingContentUri)
        try {
            restarted.retry(id1)
            fail("Uncertain SAF rename must never restart transfer")
        }catch(_:IllegalStateException){}
        assertEquals(temporary,A3AcquisitionLedger(store).get(id1)?.contentUri)
        assertEquals(listOf(renamed),A3AcquisitionLedger(store).get(id1)?.destinationUriAliases)
    }

    @Test fun changedSafUriAliasCannotBeReservedByAnotherAcquisition() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        ready(ledger,id1)
        ready(ledger,id2)
        val temporary="content://saf.test/tree/root/document/temp-3"
        val renamed="content://saf.test/tree/root/document/renamed-4"
        ledger.reserveDestination(id1,temporary)
        ledger.recordDestinationUriAlias(id1,temporary,renamed)
        try {
            ledger.reserveDestination(id2,renamed)
            fail("Observed renamed URI must remain globally owned by the uncertain acquisition")
        }catch(_:IllegalStateException){}
    }

    @Test fun explicitSafReconciliationCanSelectObservedRenamedUriWithoutLosingOriginal() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        ready(ledger,id1)
        val temporary="content://saf.test/tree/root/document/temp-5"
        val renamed="content://saf.test/tree/root/document/renamed-6"
        ledger.reserveDestination(id1,temporary)
        ledger.recordDestinationUriAlias(id1,temporary,renamed)
        val recovered=ledger.reconcile(id1,renamed,128)
        assertEquals(A3AcquisitionLedger.Phase.RECONCILE,recovered.phase)
        assertEquals(renamed,recovered.contentUri)
        assertEquals(listOf(temporary),recovered.destinationUriAliases)
        assertEquals(renamed,A3AcquisitionLedger(store).get(id1)?.contentUri)
    }


    private fun exactPreparedEntry():SoulseekBatchPlan.Entry {
        val recording="11111111-1111-4111-8111-111111111111"
        val release="22222222-2222-4222-8222-222222222222"
        val group="33333333-3333-4333-8333-333333333333"
        val profile=A0SoulseekQualityProfiles.snapshot(
            DownloadQualityProfile.HIGH_QUALITY)
        val intent=A0CanonicalAcquisitionIntent.confirmedCatalog(
            title="Magnetic",
            ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                recordingMbid=recording,releaseMbid=release,
                releaseGroupMbid=group),
            artistCredits=listOf("ILLIT"),
            requestedAlbum="SUPER REAL ME",
            strictExactRelease=true,
            expectedDurationSeconds=161,
            quality=profile,
        )
        val prepared=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            trackMbid="44444444-4444-4444-8444-444444444444",
            query="ILLIT - Magnetic",
            intent=intent,
            catalogRecordingId="recording-entity",
            scope=A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION,
            mediumNumber=1,
            trackNumber=1,
        )
        return checkNotNull(SoulseekBatchPlan.fromPrepared(prepared))
    }

    @Test fun explicitManualReviewResolvesCanonicalRecordingNotTrackMbid() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        val entry=exactPreparedEntry()
        assertNotEquals(entry.trackId,entry.recordingIdentity)
        val slot=entry.toA3AutomaticSlot(id1)
        assertEquals(entry.recordingIdentity,slot.recordingId)
        assertEquals(entry.trackId,slot.canonicalTarget?.trackMbid)
        assertEquals("11111111-1111-4111-8111-111111111111",
            slot.canonicalTarget?.recordingMbid)
        assertTrue(slot.compatibilityRecordingIds.contains(entry.trackId))
        ledger.reserveAutomaticBatch(listOf(slot))
        val existing=ledger.reservedForExplicitManualReview(entry)
        assertEquals(id1,existing?.id)
        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,existing?.phase)
        try {
            ledger.reservedForExplicitManualReview(
                entry.trackId,entry.query,entry.album)
            fail("A Track MBID must not match a Recording-level A3 reservation")
        }catch(_:A3AcquisitionLedger.AutomaticIdentityAlreadyReserved) {}
    }

    @Test fun availableAutomaticEntriesAreCandidatesOnlyAfterDurablePublication() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        val identity="musicbrainz:recording:11111111-1111-4111-8111-111111111111"
        val compatibility="musicbrainz:recording:22222222-2222-4222-8222-222222222222"
        val target=A3AcquisitionLedger.CanonicalTarget(
            "11111111-1111-4111-8111-111111111111",
            "33333333-3333-4333-8333-333333333333",
            "44444444-4444-4444-8444-444444444444",
            "55555555-5555-4555-8555-555555555555",
        )
        val otherRelease=A3AcquisitionLedger.CanonicalTarget(
            "11111111-1111-4111-8111-111111111111",
            "66666666-6666-4666-8666-666666666666",
            "77777777-7777-4777-8777-777777777777",
            "55555555-5555-4555-8555-555555555555",
        )
        val qualityKey="LOSSLESS|true|FLAC||44,100|16"
        val targetSlot=A3AcquisitionLedger.AutomaticSlot(
            "overlap-candidate",identity,"Artist - Title","Album",
            canonicalTarget=target,qualityProfileKey=qualityKey,
        )
        ledger.reserveAutomaticBatch(listOf(A3AcquisitionLedger.AutomaticSlot(
            id1,identity,"Artist - Title","Album",
            compatibilityRecordingIds=listOf(compatibility),canonicalTarget=target,
            qualityProfileKey=qualityKey)))
        assertTrue(ledger.availableAutomaticEntries(identity,targetSlot).isEmpty())
        assertTrue(ledger.availableAutomaticEntries(compatibility,targetSlot).isEmpty())
        listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,A3AcquisitionLedger.Phase.PUBLISHING).forEach {
            ledger.advance(id1,it)
        }
        ledger.available(id1,"content://media/external/audio/media/99",128,"b".repeat(64))
        assertEquals(listOf(id1),ledger.availableAutomaticEntries(identity,targetSlot).map { it.id })
        assertEquals(listOf(id1),ledger.availableAutomaticEntries(compatibility,targetSlot).map { it.id })
        val reloaded=A3AcquisitionLedger(store)
        assertEquals(listOf(id1),reloaded.availableAutomaticEntries(identity,targetSlot).map { it.id })
        assertTrue(reloaded.availableAutomaticEntries(identity,targetSlot.copy(
            canonicalTarget=otherRelease,
        )).isEmpty())
        assertTrue(reloaded.availableAutomaticEntries(identity,targetSlot.copy(
            qualityProfileKey="HIGH_QUALITY|true|MP3||320|16",
        )).isEmpty())
    }

    @Test fun onlyFailedAutomaticSlotsWithoutAnyDestinationCanBeRetried() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        val failedIdentity="musicbrainz:recording:11111111-1111-4111-8111-111111111111"
        val savedIdentity="musicbrainz:recording:22222222-2222-4222-8222-222222222222"
        val batch=listOf(
            A3AcquisitionLedger.AutomaticSlot(id1,failedIdentity,"Artist - Failed","Album"),
            A3AcquisitionLedger.AutomaticSlot(id2,savedIdentity,"Artist - Saved","Album"),
        )
        ledger.reserveAutomaticBatch(batch)
        ledger.advance(id1,A3AcquisitionLedger.Phase.SEARCHING)
        ledger.advance(id1,A3AcquisitionLedger.Phase.FAILED)
        listOf(A3AcquisitionLedger.Phase.SEARCHING,A3AcquisitionLedger.Phase.AWAITING_SELECTION,
            A3AcquisitionLedger.Phase.SELECTED,A3AcquisitionLedger.Phase.TRANSFERRING,
            A3AcquisitionLedger.Phase.STAGED,A3AcquisitionLedger.Phase.PUBLISHING).forEach {
            ledger.advance(id2,it)
        }
        ledger.available(id2,"content://media/external/audio/media/52",128,"a".repeat(64))

        assertEquals(setOf(id1),ledger.releaseRetryableFailedAutomaticSlots(
            listOf(id1,id2),setOf(id1,id2)))
        assertNull(ledger.get(id1))
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,ledger.get(id2)?.phase)
        // A3 history alone does not prove that an AVAILABLE URI is still a
        // readable local track. The live library preflight owns that decision.
        ledger.reserveAutomaticBatch(listOf(batch.first().copy(id="20e39a2c-8bbd-458d-b62e-c1ae490dad3f")))
        ledger.reserveAutomaticBatch(listOf(batch.last().copy(id="30e39a2c-8bbd-458d-b62e-c1ae490dad3f")))
        assertEquals(A3AcquisitionLedger.Phase.AVAILABLE,ledger.get(id2)?.phase)
        assertEquals(A3AcquisitionLedger.Phase.REQUESTED,
            ledger.get("30e39a2c-8bbd-458d-b62e-c1ae490dad3f")?.phase)
    }

    @Test fun failedAutomaticReservationWithUncertainDestinationCannotBeRetried() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        val entry=A3AcquisitionLedger.AutomaticSlot(
            id1,"musicbrainz:recording:11111111-1111-4111-8111-111111111111",
            "Artist - Title","Album")
        ledger.reserveAutomaticBatch(listOf(entry))
        ledger.advance(id1,A3AcquisitionLedger.Phase.SEARCHING)
        ledger.advance(id1,A3AcquisitionLedger.Phase.AWAITING_SELECTION)
        ledger.advance(id1,A3AcquisitionLedger.Phase.SELECTED)
        ledger.advance(id1,A3AcquisitionLedger.Phase.TRANSFERRING)
        ledger.advance(id1,A3AcquisitionLedger.Phase.STAGED)
        ledger.advance(id1,A3AcquisitionLedger.Phase.PUBLISHING)
        ledger.reserveDestination(id1,"content://media/external/audio/media/88")
        ledger.reconcile(id1,"content://media/external/audio/media/88",128)
        assertTrue(ledger.releaseRetryableFailedAutomaticSlots(listOf(id1),setOf(id1)).isEmpty())
        assertNotNull(ledger.get(id1))
    }

    @Test fun coldStartReleasesOnlyAutomaticRequestsThatNeverStartedSearch() {
        val store=MemoryStore()
        val ledger=A3AcquisitionLedger(store)
        val notStarted=A3AcquisitionLedger.AutomaticSlot(
            id1,"musicbrainz:recording:11111111-1111-4111-8111-111111111111",
            "Artist - Not started","Album",
        )
        val started=A3AcquisitionLedger.AutomaticSlot(
            id2,"musicbrainz:recording:22222222-2222-4222-8222-222222222222",
            "Artist - Search started","Album",
        )
        ledger.reserveAutomaticBatch(listOf(notStarted,started))
        ledger.advance(id2,A3AcquisitionLedger.Phase.SEARCHING)

        val restarted=A3AcquisitionLedger(store)
        assertEquals(2,restarted.interruptActiveOnColdStart())
        assertNull(restarted.get(id1))
        assertEquals(A3AcquisitionLedger.Phase.INTERRUPTED,restarted.get(id2)?.phase)
        assertEquals(0,restarted.interruptActiveOnColdStart())
    }

    @Test fun duplicateAutomaticReservationReportsOnlySanitizedExistingPhases() {
        val ledger=A3AcquisitionLedger(MemoryStore())
        val recording="musicbrainz:recording:11111111-1111-4111-8111-111111111111"
        ledger.reserveAutomaticBatch(listOf(
            A3AcquisitionLedger.AutomaticSlot(id1,recording,"Artist - Title","Album"),
        ))
        try {
            ledger.reserveAutomaticBatch(listOf(
                A3AcquisitionLedger.AutomaticSlot(
                    "20e39a2c-8bbd-458d-b62e-c1ae490dad3f",recording,
                    "Artist - Title","Album"),
            ))
            fail("Existing recording reservation must remain fenced")
        } catch(error:A3AcquisitionLedger.AutomaticIdentityAlreadyReserved) {
            assertEquals(mapOf(A3AcquisitionLedger.Phase.REQUESTED to 1),error.conflictingPhases)
            assertFalse(error.toString().contains(recording))
            assertFalse(error.toString().contains(id1))
        }
    }

}
