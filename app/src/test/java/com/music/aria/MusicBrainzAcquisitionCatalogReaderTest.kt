package com.music.aria

import androidx.room.Room
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionResolver
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.data.catalog.*
import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.SoulseekAutoQueueAdmission
import com.music.aria.download.SoulseekAutoAttemptGuard
import com.music.aria.acquisition.a0.A0AutoCandidateSelectionPolicy
import com.music.aria.acquisition.a0.A0ObservedCandidateHandoff
import com.music.aria.acquisition.a0.A0SoulseekSearchFile
import com.music.aria.acquisition.a0.A0SoulseekSearchResponse
import com.music.aria.acquisition.a0.A0CanonicalAlbumPolicy
import com.music.aria.acquisition.a0.A0V2RecoveryRound
import com.music.aria.acquisition.a0.A0V2SelectionPolicy
import java.net.Socket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class MusicBrainzAcquisitionCatalogReaderTest {
    @Test fun canonicalDuplicateFencesSurviveLegacyJournalAndRestart() {
        class Store(var raw:String?=null):A3AcquisitionLedger.Store {
            override fun read()=raw
            override fun commit(raw:String):Boolean { this.raw=raw;return true }
        }
        val rec="11111111-1111-4111-8111-111111111111"
        val track="66666666-6666-4666-8666-666666666666"
        val canonical="musicbrainz:recording:$rec"
        val first="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val second="bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        fun legacy(id:String,recording:String)=A3AcquisitionLedger.AutomaticSlot(
            id,recording,"Artist - Song","Old Album")
        fun modern(id:String)=A3AcquisitionLedger.AutomaticSlot(
            id,canonical,"Artist - Renamed Song","New Album",listOf(rec,track,"internal-recording"))
        fun blocked(action:()->Unit) {
            try { action();fail("duplicate recording fence must hold") }
            catch(_:A3AcquisitionLedger.AutomaticIdentityAlreadyReserved) {}
        }
        for(oldId in listOf(rec,track,"internal-recording")) {
            val old=Store();A3AcquisitionLedger(old).reserveAutomaticBatch(listOf(legacy(first,oldId)))
            // Simulate an earlier version which never wrote the optional field.
            old.raw=old.raw!!.replace(",\"autoCompatibilityDigests\":[]","")
            val reopened=A3AcquisitionLedger(old)
            val before=old.raw
            blocked { reopened.reserveAutomaticBatch(listOf(modern(second))) }
            assertEquals(before,old.raw)
        }
        val store=Store();A3AcquisitionLedger(store).reserveAutomaticBatch(listOf(modern(first)))
        assertFalse(store.raw!!.contains(rec));assertFalse(store.raw!!.contains(track))
        assertFalse(store.raw!!.contains("internal-recording"))
        val reopened=A3AcquisitionLedger(store)
        for(oldId in listOf(rec,track,"internal-recording")) {
            blocked { reopened.reserveAutomaticBatch(listOf(legacy(second,oldId))) }
            blocked { reopened.reservedForExplicitManualReview(oldId,"Artist - Renamed Song","New Album") }
        }
        assertEquals(first,reopened.reservedForExplicitManualReview(canonical,
            "Artist - Renamed Song","New Album")?.id)
        val fresh=Store();val ledger=A3AcquisitionLedger(fresh)
        blocked { ledger.reserveAutomaticBatch(listOf(modern(first),legacy(second,track))) }
        assertNull(fresh.raw);assertTrue(ledger.all().isEmpty())
    }

    @Test fun matchingPeerFolderCannotProveExactCatalogEdition() {
        val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.HIGH_QUALITY)
        val prepared=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            "66666666-6666-4666-8666-666666666666","ILLIT - Magnetic",
            A0CanonicalAcquisitionIntent.confirmedCatalog(title="Magnetic",artistCredits=listOf("ILLIT"),
                requestedAlbum="SUPER REAL ME",ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                    "11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222"),
                strictExactRelease=true,expectedDurationSeconds=161,quality=quality))
        val entry=SoulseekBatchPlan.fromPrepared(prepared)!!
        val collector=A0ObservedCandidateHandoff(Socket(),"local",177,true,
            searchPhrase=entry.query,requestedAlbum=entry.album,
            expectedDurationSeconds=161,qualityProfile=quality,collectReleaseShadow=true)
        val file=A0SoulseekSearchFile("Shared\\ILLIT\\SUPER REAL ME\\ILLIT - Magnetic.mp3",
            6_440_000L,"mp3",mapOf(0 to 320,1 to 161))
        collector.offerParsed(A0SoulseekSearchResponse("peer",177,listOf(file),emptyList(),true,128_000,0),"peer")
        val offers=collector.releaseShadowChoices()
        assertEquals(1,offers.size)
        val legacy=A0AutoCandidateSelectionPolicy.preview(entry.copy(prepared=null),offers,quality)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.PROVISIONAL,legacy.status)
        val exact=A0AutoCandidateSelectionPolicy.preview(entry,offers,quality)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.MANUAL_REVIEW,exact.status)
        assertEquals(1,exact.rejectionDetails.album[A0CanonicalAlbumPolicy.Reason.EXACT_RELEASE_NOT_PROVEN])
        val direct=A0AutoCandidateSelectionPolicy.preview(entry.copy(directMusicBrainzSource=true),offers,quality)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.PROVISIONAL,direct.status)
        assertFalse(direct.canTransfer)
        assertEquals(A0AutoCandidateSelectionPolicy.Reason.INVALID_TARGET,
            A0AutoCandidateSelectionPolicy.preview(entry.copy(album="Other"),offers,quality).reason)
        val recordingIntent=A0CanonicalAcquisitionIntent.confirmedCatalog(title="Magnetic",
            artistCredits=listOf("ILLIT"),requestedAlbum="SUPER REAL ME",ids=prepared.intent.ids!!,
            strictExactRelease=false,expectedDurationSeconds=161,quality=quality)
        // A bare false flag must not change the original scope.
        assertNull(SoulseekBatchPlan.fromPrepared(A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            prepared.trackMbid,prepared.query,recordingIntent)))
        val recording=SoulseekBatchPlan.fromPrepared(A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            prepared.trackMbid,prepared.query,recordingIntent,scope=
                A0MusicBrainzAcquisitionCatalogReader.Scope.RECORDING_IN_RELEASE_CONTEXT))!!
        assertEquals(entry.recordingIdentity,recording.recordingIdentity)
        val provisional=A0AutoCandidateSelectionPolicy.preview(recording,offers,quality)
        assertEquals(A0AutoCandidateSelectionPolicy.Status.PROVISIONAL,provisional.status)
        assertFalse(provisional.canTransfer)
        assertFalse(SoulseekBatchPlan.scopesMatchBatch(listOf(entry,recording)))
        assertTrue(SoulseekAutoQueueAdmission.allows(listOf(recording),true,true,true,true))
        assertEquals(A0AutoCandidateSelectionPolicy.Reason.INVALID_TARGET,
            A0AutoCandidateSelectionPolicy.preview(recording.copy(album="Other"),offers,quality).reason)
        assertEquals(A0AutoCandidateSelectionPolicy.Reason.INVALID_TARGET,
            A0AutoCandidateSelectionPolicy.preview(recording,offers,
                A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                    preset=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS)).reason)
    }

    @Test fun onlyExactEditionTrackLinksConfirmRelationAndNeverInventAliases() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao=db.catalogDao()
            val rec="11111111-1111-4111-8111-111111111111"
            val release="22222222-2222-4222-8222-222222222222"
            val group="33333333-3333-4333-8333-333333333333"
            val other="44444444-4444-4444-8444-444444444444"
            val missing="55555555-5555-4555-8555-555555555555"
            dao.upsertRecording(RecordingEntity("recording","Song","Artist",180_000))
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group","Album","Artist","Album",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",rec,"recording"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release-group",group,"group"))
            for((id,mbid) in listOf("edition" to release,"other-edition" to other)) {
                dao.upsertRelease(ReleaseEntity(id,"Album","Artist",null))
                dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",mbid,id))
                dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group",id))
            }
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid="66666666-6666-4666-8666-666666666666",
                releaseId="edition",recordingId="recording",mediumNumber=1,
                trackNumber=1,title="Song",durationMs=180_000,
                artistDisplay="Artist"))
            dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                releaseId="edition",mbid=release,title="Album (Expanded)",
                artistDisplay="Various Artists",releaseDate=null,country=null,
                status="Official",fetchedAtEpochMs=1L))
            val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
            val track="66666666-6666-4666-8666-666666666666"
            val prepared=reader.prepareTrack(release,rec,track,group)!!
            assertEquals("Artist - Song",prepared.query)
            assertEquals(track,prepared.trackMbid)
            assertEquals("Album (Expanded)",prepared.intent.requestedAlbum)
            assertEquals(180,prepared.intent.expectedDurationSeconds)
            assertTrue(prepared.intent.strictExactRelease)
            assertFalse(prepared.authorizesTransfer)
            assertEquals(release,prepared.intent.ids?.releaseMbid)
            assertEquals(rec,prepared.intent.ids?.recordingMbid)
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,
                reader.preflight(listOf(prepared)))
            val recordingRequest=reader.prepareRecordingFromTrack(release,rec,track,group)!!
            assertTrue(recordingRequest.matchesFresh(
                reader.prepareRecordingFromSlot(rec,track)!!))
            val storedTrack=dao.catalogMusicBrainzTrack(track)!!
            dao.upsertCatalogMusicBrainzTrack(storedTrack.copy(trackNumber=2))
            val moved=reader.prepareRecordingFromSlot(rec,track)!!
            assertFalse(recordingRequest.matchesFresh(moved))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,
                reader.preflight(listOf(recordingRequest)))
            dao.upsertCatalogMusicBrainzTrack(storedTrack)
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,
                reader.preflight(listOf(recordingRequest)))
            val incomplete=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
                recordingRequest.trackMbid,recordingRequest.query,recordingRequest.intent,
                recordingRequest.catalogRecordingId,recordingRequest.scope)
            assertFalse(incomplete.matchesFresh(recordingRequest))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,
                reader.preflight(listOf(incomplete)))
            // The bridge accepts only a preidentified local Recording entity,
            // not a raw MBID, display title or provider-native key.
            val known=reader.prepareKnownRecording("recording")!!
            assertEquals(track,known.trackMbid)
            assertTrue(known.requiresUniqueRecordingSlot)
            assertFalse(known.authorizesTransfer)
            assertNull(reader.prepareKnownRecording(rec))
            assertNull(reader.prepareKnownRecording("Song"))
            assertNull(reader.prepareKnownRecording("recording",missing))
            val explicitKnown=reader.prepareKnownRecording("recording",track)!!
            assertFalse(known.matchesFresh(explicitKnown))
            assertEquals(track,explicitKnown.trackMbid)
            assertFalse(explicitKnown.requiresUniqueRecordingSlot)
            val unique=reader.prepareUniqueRecording(rec)!!
            assertEquals(recordingRequest.trackMbid,unique.trackMbid)
            assertEquals(recordingRequest.scope,unique.scope)
            assertTrue(unique.requiresUniqueRecordingSlot)
            assertNull(reader.prepareUniqueRecording(missing))
            assertEquals(track,reader.prepareRecordingFromSlot(rec,track)?.trackMbid)
            assertNull(reader.prepareRecordingFromSlot(missing,track))
            assertNull(reader.prepareRecordingFromSlot(rec,missing))
            // Two valid editions: a search-only recording must abstain, while
            // an explicit track on either page retains its own album context.
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=missing,releaseId="other-edition",recordingId="recording",mediumNumber=1,
                trackNumber=1,title="Song",durationMs=180_000,artistDisplay="Artist"))
            dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                releaseId="other-edition",mbid=other,title="Other Album",artistDisplay="Artist",
                releaseDate=null,country=null,status="Official",fetchedAtEpochMs=1L))
            assertNull(reader.prepareUniqueRecording(rec))
            assertNull(reader.prepareKnownRecording("recording"))
            assertEquals(missing,reader.prepareKnownRecording("recording",missing)?.trackMbid)
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,reader.preflight(listOf(unique)))
            val otherSlot=reader.prepareRecordingFromSlot(rec,missing)!!
            assertEquals(other,otherSlot.intent.ids?.releaseMbid)
            assertEquals("Other Album",otherSlot.intent.requestedAlbum)
            // All external providers enter through the same ordered canonical
            // proof; two editions of the same recording cannot be confused.
            for(provider in A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.values()) {
                val proof=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(provider,
                    "source-album",other,group,listOf(A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                        "source-track",rec,1,1)))
                val matched=reader.prepareReconciledRecording(proof,"source-album","source-track")!!
                assertEquals(missing,matched.trackMbid)
                assertEquals(other,matched.intent.ids?.releaseMbid)
                assertNull(reader.prepareReconciledRecording(proof,"wrong-album","source-track"))
                assertNull(reader.prepareReconciledRecording(proof,"source-album","wrong-track"))
                val wrong=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(provider,
                    "source-album",other,group,listOf(A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                        "source-track",rec,1,2)))
                assertNull(reader.prepareReconciledRecording(wrong,"source-album","source-track"))
                val incomplete=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(provider,
                    "source-album",other,group,emptyList())
                assertNull(reader.prepareReconciledRecording(incomplete,"source-album","source-track"))
            }
            assertEquals(release,reader.prepareRecordingFromSlot(rec,track)?.intent?.ids?.releaseMbid)
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,reader.preflight(listOf(otherSlot)))
            dao.deleteObsoleteCatalogMusicBrainzTracks("other-edition",listOf(missing))
            assertNull(reader.prepareRecordingFromSlot(rec,missing))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,reader.preflight(listOf(otherSlot)))
            assertEquals(track,reader.prepareUniqueRecording(rec)?.trackMbid)
            assertFalse(recordingRequest.intent.strictExactRelease)
            assertEquals(prepared.intent.requestedAlbum,recordingRequest.intent.requestedAlbum)
            assertEquals(prepared.compatibilityRecordingIds,recordingRequest.compatibilityRecordingIds)
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,
                reader.preflight(listOf(recordingRequest)))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,
                reader.preflight(listOf(prepared,recordingRequest)))
            assertNull(reader.prepareRecordingFromTrack(other,rec,track,group))
            fun asset(id:String,provider:String,recording:String)=MediaAssetEntity(
                id=id,recordingId=recording,provider=provider,sourceKey=id,
                uri="content://media/external/audio/media/$id",path=null,
                dateAddedSeconds=null,dateModifiedSeconds=null,artworkUri=null)
            dao.upsertRecording(RecordingEntity("homonym","Song","Artist",180_000))
            dao.upsertMediaAsset(asset("1","local-mediastore","homonym"))
            dao.upsertMediaAsset(asset("2","remote-provider","recording"))
            assertEquals(track,reader.prepareKnownAssetRecording(
                "recording","2","remote-provider")?.trackMbid)
            assertNull(reader.prepareKnownAssetRecording("homonym","2","remote-provider"))
            assertNull(reader.prepareKnownAssetRecording("recording","2","different-provider"))
            assertNull(reader.prepareKnownAssetRecording("recording","missing","remote-provider"))
            assertNull(reader.prepareKnownAssetRecording("homonym","1","local-mediastore"))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,
                reader.preflight(listOf(prepared)))
            dao.upsertMediaAsset(asset("3","local-mediastore","recording"))
            assertNull(reader.prepareKnownRecording("recording",track))
            assertNull(reader.prepareKnownAssetRecording("recording","2","remote-provider"))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.LOCAL_ASSET_CLAIM,
                reader.preflight(listOf(prepared)))
            dao.deleteMediaAsset("local-mediastore","3")
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.READY,
                reader.preflight(listOf(prepared)))
            val entry=SoulseekBatchPlan.fromPrepared(prepared)!!
            assertSame(prepared,entry.copy().prepared)
            assertEquals(track,entry.trackId)
            assertEquals("musicbrainz:recording:$rec",entry.recordingIdentity)
            assertEquals(setOf(rec,track,"recording"),prepared.compatibilityRecordingIds.toSet())
            val legacyEntry=entry.copy(trackId=rec,query="Artist - Old Song",album="Old Album",prepared=null)
            val legacyGuard=SoulseekAutoAttemptGuard()
            assertTrue(legacyGuard.reserve(listOf(legacyEntry)))
            assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
                legacyGuard.refusal(listOf(entry)))
            legacyGuard.rollback(listOf(legacyEntry))
            assertTrue(legacyGuard.reserve(listOf(entry)))
            assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
                legacyGuard.refusal(listOf(legacyEntry)))
            legacyGuard.rollback(listOf(entry))
            assertEquals(0,legacyGuard.slotCount)
            assertTrue(legacyGuard.reserve(listOf(legacyEntry)))
            assertTrue(entry.canonicalMetadataMatches())
            assertFalse(entry.copy(album="Other").canonicalMetadataMatches())
            assertFalse(entry.copy(trackId=rec).canonicalMetadataMatches())
            assertFalse(entry.copy(query="Other - Song").canonicalMetadataMatches())
            assertFalse(entry.copy(durationSeconds=181).canonicalMetadataMatches())
            assertTrue(entry.matchesQuality(A0CanonicalAcquisitionIntent.QualityProfileSnapshot()))
            assertFalse(entry.matchesQuality(A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                preset=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS)))
            assertTrue(SoulseekAutoQueueAdmission.allows(listOf(entry),true,true,true,true))
            assertFalse(SoulseekAutoQueueAdmission.allows(listOf(entry.copy(album="Other")),true,true,true,true))
            val second=A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(missing,prepared.query,
                A0CanonicalAcquisitionIntent.confirmedCatalog(title="Song",artistCredits=listOf("Artist"),
                    requestedAlbum="Other Album",ids=A0CanonicalAcquisitionIntent.CanonicalIds(rec,other,group),
                    strictExactRelease=true,expectedDurationSeconds=180))
            val secondEntry=SoulseekBatchPlan.fromPrepared(second)!!
            assertFalse(SoulseekAutoQueueAdmission.allows(listOf(entry,secondEntry),true,true,true,true))
            val guard=SoulseekAutoAttemptGuard()
            assertTrue(guard.reserve(listOf(entry)))
            assertEquals(SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
                guard.refusal(listOf(secondEntry)))
            guard.rollback(listOf(entry))
            assertTrue(guard.reserve(listOf(secondEntry)))
            assertNull(reader.prepareTrack(other,rec,track,group))
            assertNull(reader.prepareTrack(release,rec,missing,group))
            assertNull(reader.prepareTrack(release,missing,track,group))
            assertNull(reader.prepareTrack(release,rec,track,missing))
            assertNull(reader.prepareTrack(release,rec,"Song",group))
            val resolver=reader.resolver()
            fun intent(edition:String=release,groupId:String=group)=
                A0CanonicalAcquisitionIntent.confirmedCatalog(
                    title="Song",requestedAlbum="Album",
                    ids=A0CanonicalAcquisitionIntent.CanonicalIds(rec,edition,groupId))
            val result=resolver.resolve(intent())
            assertEquals(A0CanonicalAcquisitionResolver.Status.CONFIRMED_RELATION,result.status)
            assertFalse(result.hasVerifiedAlbumLabel(intent(),"Album"))
            assertFalse(result.authorizesTransfer)
            assertEquals(A0CanonicalAcquisitionResolver.Status.PARTIAL,resolver.resolve(intent(other)).status)
            assertEquals(A0CanonicalAcquisitionResolver.Status.MISSING,resolver.resolve(intent(missing)).status)
            assertEquals(A0CanonicalAcquisitionResolver.Status.CONTRADICTED,resolver.resolve(intent(groupId=missing)).status)
            // A second group edge is ambiguous even if that group has no MBID.
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("unmapped","Album","Artist","Album",null))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("unmapped","other-edition"))
            assertEquals(A0CanonicalAcquisitionResolver.Status.AMBIGUOUS,resolver.resolve(intent(other)).status)
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",missing,"recording"))
            assertNull(reader.prepareTrack(release,rec,track,group))
            assertEquals(A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET,
                reader.preflight(listOf(prepared)))
            assertEquals(A0CanonicalAcquisitionResolver.Status.AMBIGUOUS,resolver.resolve(intent()).status)
            assertNull(reader.prepareUniqueRecording(rec))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",missing,"edition"))
            assertEquals(A0CanonicalAcquisitionResolver.Status.AMBIGUOUS,resolver.resolve(intent()).status)
        } finally { db.close() }
    }

    @Test fun preparedEditionBatchRetainsCompleteOrderedProofAndRevalidates()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao=db.catalogDao()
            val release="22222222-2222-4222-8222-222222222222"
            val group="33333333-3333-4333-8333-333333333333"
            dao.upsertRelease(ReleaseEntity("edition","Album","Artist",null))
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group","Album","Artist","Album",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",release,"edition"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release-group",group,"group"))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group","edition"))
            dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                releaseId="edition",mbid=release,title="Album",artistDisplay="Artist",
                releaseDate=null,country=null,status="Official",fetchedAtEpochMs=1L))
            fun rec(n:Int)="11111111-1111-4111-8111-"+n.toString().padStart(12,'0')
            fun track(n:Int)="44444444-4444-4444-8444-"+n.toString().padStart(12,'0')
            val titles=listOf("Morning","Song","Evening","Sunshine")
            val slots=(1..4).map { n ->
                dao.upsertRecording(RecordingEntity("rec"+n,titles[n-1],"Artist",180_000))
                dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",rec(n),"rec"+n))
                dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                    trackMbid=track(n),releaseId="edition",recordingId="rec"+n,
                    mediumNumber=1,trackNumber=n,title=titles[n-1],durationMs=180_000,artistDisplay="Artist"))
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("source-"+n,rec(n),1,n)
            }
            fun edition(s:List<A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot>)=
                A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
                    A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
                    "source-album",release,group,s)
            val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
            val graph=com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail(
                musicBrainzId=release,groupMbid=group,title="Album",artistDisplay="Artist",
                country=null,releaseDate=null,tracks=(1..4).map { n ->
                    com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack(
                        track(n),rec(n),titles[n-1],1,n,180_000,artistDisplay="Artist")
                },hasCompleteTracklist=true,status="Official",artistCreditNames=listOf("Artist"),
                completeness=com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness(true,true,true))
            val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()
            val direct=checkNotNull(reader.prepareDirectEdition(graph,quality))
            assertEquals((1..4).map { track(it) },direct.map { it.trackMbid })
            assertNull(reader.prepareDirectEdition(graph.copy(hasCompleteTracklist=false),quality))
            assertNull(reader.prepareDirectEdition(graph.copy(tracks=graph.tracks.dropLast(1)),quality))
            assertNull(reader.prepareDirectEdition(graph.copy(tracks=graph.tracks.map {
                if(it.trackNumber==1)it.copy(title="Different") else it
            }),quality))
            val keys=slots.map { it.sourceTrackKey }
            val preparedBatch=reader.prepareReconciledEditionBatch(edition(slots),"source-album",keys)!!
            assertFalse(preparedBatch.authorizesTransfer)
            assertTrue(reader.revalidateReconciledEditionBatch(preparedBatch))
            val batch=preparedBatch.entries
            assertEquals((1..4).map { track(it) },batch.map { it.trackId })
            assertTrue(batch.all { it.prepared?.scope==
                A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION })
            assertTrue(batch.all { it.prepared?.authorizesTransfer==false })
            assertTrue(SoulseekBatchPlan.scopesMatchBatch(batch))
            assertTrue(SoulseekAutoQueueAdmission.allows(batch,true,true,true,true))
            assertFalse(SoulseekBatchPlan.scopesMatchBatch(batch.reversed()))
            assertFalse(SoulseekBatchPlan.scopesMatchBatch(
                batch.dropLast(1)+batch.last().copy(prepared=null)))
            assertFalse(SoulseekAutoQueueAdmission.allows(
                batch.dropLast(1)+batch.last().copy(prepared=null),true,true,true,true))
            assertNull(reader.prepareReconciledEditionBatch(edition(slots),"wrong-album",keys))
            assertNull(reader.prepareReconciledEditionBatch(edition(slots),"source-album",keys.reversed()))
            assertNull(reader.prepareReconciledEditionBatch(edition(slots),"source-album",keys.dropLast(1)))
            assertNull(reader.prepareReconciledEditionBatch(
                edition(slots.dropLast(1)),"source-album",keys.dropLast(1)))
            val beforeMove=dao.catalogMusicBrainzTrack(track(4))!!
            dao.upsertCatalogMusicBrainzTrack(beforeMove.copy(trackNumber=5))
            assertFalse(reader.revalidateReconciledEditionBatch(preparedBatch))
            dao.upsertCatalogMusicBrainzTrack(beforeMove)
            assertTrue(reader.revalidateReconciledEditionBatch(preparedBatch))
            val proofKey=com.music.aria.acquisition.a0.A0ProviderEditionProof.Key(
                com.music.aria.acquisition.a0.A0ProviderEditionProof.Provider.ITUNES,"br","itunes:br:album:123")
            val canonicalSlots=slots.mapIndexed { index,slot ->
                com.music.aria.acquisition.a0.A0ProviderEditionProof.CanonicalSlot(
                    track(index+1),slot.recordingMbid,slot.mediumNumber,slot.trackNumber)
            }
            val providerSource=com.music.aria.acquisition.a0.A0ProviderEditionProof.Source(
                proofKey,"revision-1",true,slots.map {
                    com.music.aria.acquisition.a0.A0ProviderEditionProof.SourceSlot(
                        "itunes:br:track:"+it.trackNumber,it.mediumNumber,it.trackNumber)
                })
            val providerCanonical=com.music.aria.acquisition.a0.A0ProviderEditionProof.Canonical(
                release,group,canonicalSlots)
            val crosswalk=com.music.aria.acquisition.a0.A0ProviderEditionProof.Crosswalk(
                proofKey,"revision-1",release,group,providerSource.slots.zip(canonicalSlots).map { (slot,canonical) ->
                    com.music.aria.acquisition.a0.A0ProviderEditionProof.Claim(slot.key,canonical,
                        com.music.aria.acquisition.a0.A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT)
                })
            val proof=checkNotNull(com.music.aria.acquisition.a0.A0ProviderEditionProof.evaluate(
                providerSource,providerCanonical,crosswalk))
            val providerBatch=checkNotNull(reader.prepareProviderEditionBatch(proof){true})
            assertProviderPreviewBoundary(providerBatch,4)
            assertTrue(reader.revalidateProviderEditionBatch(providerBatch,proof){true})
            val wrongSlots=canonicalSlots.toMutableList().apply {
                this[0]=this[0].copy(trackMbid="99999999-9999-4999-8999-999999999999")
            }
            val wrongProof=checkNotNull(com.music.aria.acquisition.a0.A0ProviderEditionProof.evaluate(
                providerSource,providerCanonical.copy(slots=wrongSlots),
                crosswalk.copy(claims=crosswalk.claims.zip(wrongSlots).map { (claim,slot) ->
                    claim.copy(slot=slot)
                })))
            assertNull(reader.prepareProviderEditionBatch(wrongProof){true})
            dao.upsertCatalogMusicBrainzTrack(beforeMove.copy(trackNumber=5))
            assertFalse(reader.revalidateProviderEditionBatch(providerBatch,proof){true})
            dao.upsertCatalogMusicBrainzTrack(beforeMove)
            assertFalse(reader.revalidateProviderEditionBatch(providerBatch,proof){true})
            val newBatch=checkNotNull(reader.prepareProviderEditionBatch(proof){true})
            assertTrue(reader.revalidateProviderEditionBatch(newBatch,proof){true})
            assertFalse(reader.revalidateProviderEditionBatch(newBatch,proof){false})
            assertRevokedPreviewDoesNotConsultProvider(reader,newBatch,proof)
            assertProviderFreshnessCancellation(reader,proof)
            assertInitialProviderFreshness(reader,proof)
        } finally { db.close() }
    }

    private fun assertProviderPreviewBoundary(
        batch:A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch,
        expectedCount:Int,
    ) {
        assertEquals(expectedCount,batch.trackCount)
        assertFalse(batch.authorizesTransfer)
        assertFalse(batch.authorizesPublication)
        // This is an API boundary as well as a behavioral contract.
        // No public getter may expose a queue list or the local-only batch.
        assertFalse(batch.javaClass.methods.any {
            java.util.List::class.java.isAssignableFrom(it.returnType) ||
                it.returnType==A0MusicBrainzAcquisitionCatalogReader.PreparedEditionBatch::class.java
        })
        assertFalse(A0MusicBrainzAcquisitionCatalogReader.PreparedEditionBatch::class.java
            .isAssignableFrom(batch.javaClass))
    }

    private suspend fun assertRevokedPreviewDoesNotConsultProvider(
        reader:A0MusicBrainzAcquisitionCatalogReader,
        batch:A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch,
        proof:com.music.aria.acquisition.a0.A0ProviderEditionProof.Preview,
    ) {
        var checks=0
        assertFalse(reader.revalidateProviderEditionBatch(batch,proof){checks++;true})
        assertEquals(0,checks)
    }

    private suspend fun assertInitialProviderFreshness(
        reader:A0MusicBrainzAcquisitionCatalogReader,
        proof:com.music.aria.acquisition.a0.A0ProviderEditionProof.Preview,
    ) {
        for(rejectAt in 1..2) {
            var checks=0
            assertNull(reader.prepareProviderEditionBatch(proof){++checks<rejectAt})
            assertEquals(rejectAt,checks)
        }
        for(cancelAt in 1..2) {
            var checks=0
            val expected=kotlinx.coroutines.CancellationException("initial fence")
            try {
                reader.prepareProviderEditionBatch(proof) {
                    if(++checks==cancelAt)throw expected
                    true
                }
                org.junit.Assert.fail("Cancellation must propagate")
            }catch(actual:kotlinx.coroutines.CancellationException) {
                assertTrue(actual===expected)
            }
            assertEquals(cancelAt,checks)
        }
        var checks=0
        assertNull(reader.prepareProviderEditionBatch(proof) {
            if(++checks==2)throw IllegalStateException("stale observation")
            true
        })
        assertEquals(2,checks)
        var acceptedChecks=0
        assertNotNull(reader.prepareProviderEditionBatch(proof){++acceptedChecks>0})
        assertEquals(2,acceptedChecks)
    }

    // Separate helper to avoid expanding the large runBlocking JVM method.
    private suspend fun assertProviderFreshnessCancellation(
        reader:A0MusicBrainzAcquisitionCatalogReader,
        proof:com.music.aria.acquisition.a0.A0ProviderEditionProof.Preview,
    ) {
        for(cancelAt in 1..2) {
            val batch=checkNotNull(reader.prepareProviderEditionBatch(proof){true})
            var checks=0
            val expected=kotlinx.coroutines.CancellationException("fixture cancellation")
            try {
                reader.revalidateProviderEditionBatch(batch,proof) {
                    if(++checks==cancelAt)throw expected
                    true
                }
                org.junit.Assert.fail("Cancellation must propagate")
            }catch(actual:kotlinx.coroutines.CancellationException) {
                assertTrue(actual===expected)
            }
            assertEquals(cancelAt,checks)
            assertFalse(reader.revalidateProviderEditionBatch(batch,proof){true})
        }
        val failedBatch=checkNotNull(reader.prepareProviderEditionBatch(proof){true})
        assertFalse(reader.revalidateProviderEditionBatch(failedBatch,proof) {
            throw IllegalStateException("fixture failure")
        })
        assertFalse(reader.revalidateProviderEditionBatch(failedBatch,proof){true})
    }

    @Test fun recoveryReferenceRequiresCompleteOrderedVerifiedEditionAndFreshTarget()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao=db.catalogDao()
            val release="22222222-2222-4222-8222-222222222222"
            val group="33333333-3333-4333-8333-333333333333"
            dao.upsertRelease(ReleaseEntity("edition","Album","Artist",null))
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group","Album","Artist","Album",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",release,"edition"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release-group",group,"group"))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group","edition"))
            dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                releaseId="edition",mbid=release,title="Album",artistDisplay="Artist",
                releaseDate=null,country=null,status="Official",fetchedAtEpochMs=1L))
            fun rec(n:Int)="11111111-1111-4111-8111-"+n.toString().padStart(12,'0')
            fun track(n:Int)="44444444-4444-4444-8444-"+n.toString().padStart(12,'0')
            val titles=listOf("Morning","Song","Evening","Sunshine")
            val slots=(1..4).map { n ->
                dao.upsertRecording(RecordingEntity("rec"+n,titles[n-1],"Artist",180_000))
                dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",rec(n),"rec"+n))
                dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                    trackMbid=track(n),releaseId="edition",recordingId="rec"+n,
                    mediumNumber=1,trackNumber=n,title=titles[n-1],durationMs=180_000,artistDisplay="Artist"))
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("source-"+n,rec(n),1,n)
            }
            fun edition(s:List<A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot>)=
                A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
                    A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
                    "source-album",release,group,s)
            val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
            val target=reader.prepareRecordingFromTrack(release,rec(2),track(2),group)!!
            val siblings=reader.prepareRecoverySiblings(target,edition(slots))!!
            assertEquals(listOf(track(1),track(3),track(4)),siblings.map { it.trackId })
            assertTrue(siblings.all { it.canonicalMetadataMatches() && it.durationSeconds==180 })
            assertNull(reader.prepareRecoverySiblings(target,edition(slots.dropLast(1))))
            assertNull(reader.prepareRecoverySiblings(target,edition(slots.reversed())))
            assertNull(reader.prepareRecoverySiblings(
                reader.prepareTrack(release,rec(2),track(2),group)!!,edition(slots)))
            val profile=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                preset=A0CanonicalAcquisitionIntent.QualityPreset.HIGH_QUALITY)
            val request=SoulseekBatchPlan.fromPrepared(
                reader.prepareRecordingFromTrack(release,rec(2),track(2),group,profile)!!)!!
            fun offer(title:String):A0ObservedCandidateHandoff.Choice = Socket().use { socket ->
                val collector=A0ObservedCandidateHandoff(socket,"local",177,true,
                    searchPhrase=request.query,requestedAlbum=request.album,
                    expectedDurationSeconds=180,qualityProfile=profile,collectReleaseShadow=true)
                val file=A0SoulseekSearchFile("Shared\\Artist\\Favorites\\Artist - "+title+".mp3",
                    7_200_000L,"mp3",mapOf(0 to 320,1 to 180))
                assertTrue(collector.offerParsed(A0SoulseekSearchResponse(
                    "peer",177,listOf(file),emptyList(),true,128_000,0),"peer"))
                collector.releaseShadowChoices().single()
            }
            // A complete canonical reference does not require a title alias.
            // The same two independently observed lossless declarations can
            // be evaluated without creating any synthetic alternate title.
            val lossless=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
                preset=A0CanonicalAcquisitionIntent.QualityPreset.LOSSLESS,strict=true)
            val losslessRequest=SoulseekBatchPlan.fromPrepared(
                reader.prepareRecordingFromTrack(release,rec(2),track(2),group,lossless)!!)!!
            fun losslessOffer(peer:String,size:Long):A0ObservedCandidateHandoff.Choice =
                Socket().use { socket ->
                    val collector=A0ObservedCandidateHandoff(socket,"local",177,true,
                        searchPhrase=losslessRequest.query,requestedAlbum=losslessRequest.album,
                        expectedDurationSeconds=180,qualityProfile=lossless,collectReleaseShadow=true)
                    val file=A0SoulseekSearchFile("Shared\\Artist\\Album\\02 - Artist - Song.flac",
                        size,"flac",mapOf(1 to 180,4 to 44_100,5 to 16))
                    assertTrue(collector.offerParsed(A0SoulseekSearchResponse(
                        peer,177,listOf(file),emptyList(),true,128_000,0),peer))
                    collector.releaseShadowChoices().single()
                }
            val losslessOffers=listOf(losslessOffer("peer-a",20_000_000),
                losslessOffer("peer-b",21_000_000))
            val cohort=A0V2RecoveryRound.evaluateCanonicalCohortCatalog(losslessRequest,
                lossless,losslessOffers,reader,edition(slots),{true})
            assertEquals(com.music.aria.acquisition.a0.A0V2LosslessCohortAudit.Reason.COMPATIBLE_DECLARATIONS,
                cohort.reason)
            assertNotNull(cohort.selectedIndex)
            assertFalse(cohort.authorizesTransfer)
            // Cancellation can occur after scoring but before the fresh
            // reference is accepted. The result must then be discarded.
            var currentChecks=0
            assertNull(A0V2RecoveryRound.evaluateCanonicalCohortCatalog(losslessRequest,
                lossless,losslessOffers,reader,edition(slots),{ ++currentChecks<4 }).selectedIndex)
            assertEquals(4,currentChecks)
            assertNull(A0V2RecoveryRound.evaluateCanonicalCohortCatalog(losslessRequest,
                lossless,losslessOffers,reader,edition(slots.dropLast(1)),{true}).selectedIndex)
            assertNull(A0V2RecoveryRound.evaluateCanonicalCohortCatalog(losslessRequest,
                lossless,losslessOffers,reader,edition(slots),{false}).selectedIndex)
            assertNull(A0V2RecoveryRound.evaluateCanonicalCohortCatalog(losslessRequest,
                lossless,losslessOffers,reader,edition(slots),{true},sampleTruncated=true).selectedIndex)
            val source=offer("Song")
            val inventory=listOf(source,offer("Morning"),offer("Evening"),offer("Sunshine"))
            val inventories=listOf(A0V2RecoveryRound.Inventory(0,inventory))
            val recovered=A0V2RecoveryRound.evaluateCatalog(request,profile,listOf(source),
                reader,edition(slots),inventories)
            assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,recovered.initial.status)
            assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,recovered.final.status)
            assertEquals(0,recovered.final.selectedIndex)
            assertEquals(1,recovered.corroborated)
            assertFalse(recovered.authorizesTransfer)
            val lifecycle=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.READY,lifecycle.state)
            assertNull(lifecycle.begin())
            assertNotNull(lifecycle.beginChecked())
            assertFalse(lifecycle.authorizesTransfer)
            assertFalse(lifecycle.authorizesPublication)
            val checked=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            assertTrue(checked.refreshCatalogReference())
            assertNotNull(checked.beginChecked())
            val stalePlan=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=track(1),releaseId="edition",recordingId="rec1",
                mediumNumber=1,trackNumber=1,title="Morning",durationMs=181_000,
                artistDisplay="Artist"))
            assertNull(stalePlan.beginChecked())
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,stalePlan.state)
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=track(1),releaseId="edition",recordingId="rec1",
                mediumNumber=1,trackNumber=1,title="Morning",durationMs=180_000,
                artistDisplay="Artist"))
            assertNull(stalePlan.beginChecked())
            assertNull(stalePlan.beginChecked())
            val partialLifecycle=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots.dropLast(1)),inventories)
            assertNull(partialLifecycle.beginChecked())
            var lifecycleChecks=0
            val revokedLifecycle=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={++lifecycleChecks<3})
            assertNull(revokedLifecycle.beginChecked())
            assertEquals(3,lifecycleChecks)
            // Revocation AFTER construction must still invalidate the
            // retained plan. Restoring the generation cannot revive it.
            var active=true
            val retained=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={active})
            active=false
            assertNull(retained.beginChecked())
            active=true
            assertNull(retained.beginChecked())
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,retained.state)

            val connected=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={active})
            val connectedAttempt=checkNotNull(connected.beginChecked())
            active=false
            assertFalse(connected.accepted(connectedAttempt))
            active=true
            assertNull(connected.beginChecked())
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,connected.state)

            val accepted=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={active})
            val acceptedAttempt=checkNotNull(accepted.beginChecked())
            assertTrue(accepted.accepted(acceptedAttempt))
            active=false
            assertFalse(accepted.received(acceptedAttempt))
            active=true
            assertFalse(accepted.received(acceptedAttempt))
            assertNull(accepted.beginChecked())

            // A local canonical asset claimed after planning is a duplicate
            // fence even when the stored URI may no longer resolve.
            val duplicatePlan=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            val duplicateAsset=MediaAssetEntity(id="shadow-duplicate",recordingId="rec2",
                provider="local-mediastore",sourceKey="shadow-duplicate",
                uri="content://media/external/audio/media/shadow-duplicate",path=null,
                dateAddedSeconds=null,dateModifiedSeconds=null,artworkUri=null)
            dao.upsertMediaAsset(duplicateAsset)
            assertNull(duplicatePlan.beginChecked())
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,duplicatePlan.state)
            assertNull(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories).beginChecked())
            dao.deleteMediaAsset("local-mediastore","shadow-duplicate")
            assertNull(duplicatePlan.beginChecked())
            val restored=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            assertNotNull(restored.beginChecked())

            // A successful synthetic validation must not survive a revoked
            // request at the final boundary. This is not a real publication.
            val ready=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={active})
            val readyAttempt=checkNotNull(ready.beginChecked())
            assertTrue(ready.accepted(readyAttempt))
            assertTrue(ready.received(readyAttempt))
            val bytes=source.claim.sizeBytes
            val decoded=com.music.aria.acquisition.a0.A0AutoPostTransferTechnicalGate.Decoded(
                A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",180_000L,320,44_100,null,true)
            val tags=com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate.Tags("Song","Artist","Album")
            assertTrue(ready.validate(readyAttempt,bytes,bytes,decoded,tags))
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.VALIDATED,ready.state)
            active=false
            assertFalse(ready.beginPublicationChecked(readyAttempt))
            active=true
            assertFalse(ready.beginPublicationChecked(readyAttempt))
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,ready.state)

            // Independently change a catalog row after a successful local
            // simulation. Even with the request generation still current,
            // the checked boundary must reject the stale reference.
            val staleBoundary=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories)
            val boundaryAttempt=checkNotNull(staleBoundary.beginChecked())
            assertTrue(staleBoundary.accepted(boundaryAttempt))
            assertTrue(staleBoundary.received(boundaryAttempt))
            assertTrue(staleBoundary.validate(boundaryAttempt,bytes,bytes,decoded,tags))
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.VALIDATED,staleBoundary.state)
            assertFalse(staleBoundary.beginPublication(boundaryAttempt))
            suspend fun siblingDuration(duration:Long) {
                dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                    trackMbid=track(1),releaseId="edition",recordingId="rec1",
                    mediumNumber=1,trackNumber=1,title="Morning",durationMs=duration,
                    artistDisplay="Artist"))
            }
            siblingDuration(181_000)
            assertFalse(staleBoundary.beginPublicationChecked(boundaryAttempt))
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,staleBoundary.state)
            siblingDuration(180_000)
            assertFalse(staleBoundary.beginPublicationChecked(boundaryAttempt))

            // A predicate failure is a revoked request, not permission to
            // continue with an obsolete catalog or settings generation.
            var throwOnCheck=false
            val faulty=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories,
                requestCurrent={if(throwOnCheck)error("synthetic generation read failure") else true})
            val faultyAttempt=checkNotNull(faulty.beginChecked())
            throwOnCheck=true
            assertFalse(faulty.preAcceptanceFailure(faultyAttempt))
            assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,faulty.state)
            assertNull(faulty.beginChecked())

            // Local fixture ownership must not be consumed by a stale plan.
            // No native audio reader is reached in these rejection controls.
            val privateCache=java.nio.file.Files.createTempDirectory("v2-catalog-fixture-")
                .toRealPath().toFile()
            try {
                val owner=checkNotNull(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.create(privateCache))
                try {
                    val synthetic=ByteArray(128*1024)
                    assertTrue(owner.stage(synthetic.inputStream(),synthetic.size.toLong()))
                    val local=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                        request,profile,listOf(source),reader,edition(slots),inventories)
                    val localAttempt=checkNotNull(local.beginChecked())
                    assertTrue(local.accepted(localAttempt))
                    assertNull(com.music.aria.acquisition.a0.A0V2OwnedLocalSession.open(owner,local,localAttempt))
                    siblingDuration(181_000)
                    assertNull(com.music.aria.acquisition.a0.A0V2OwnedLocalSession.openChecked(owner,local,localAttempt))
                    assertEquals(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.State.SEALED,owner.status)
                    siblingDuration(180_000)
                    assertNull(com.music.aria.acquisition.a0.A0V2OwnedLocalSession.openChecked(owner,local,localAttempt))
                    assertEquals(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.State.SEALED,owner.status)
                    assertEquals(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
                } finally { owner.discard() }
                val secondOwner=checkNotNull(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.create(privateCache))
                try {
                    val synthetic=ByteArray(128*1024)
                    assertTrue(secondOwner.stage(synthetic.inputStream(),synthetic.size.toLong()))
                    val local=com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                        request,profile,listOf(source),reader,edition(slots),inventories)
                    val localAttempt=checkNotNull(local.beginChecked())
                    assertTrue(local.accepted(localAttempt))
                    val session=checkNotNull(com.music.aria.acquisition.a0.A0V2OwnedLocalSession.openChecked(
                        secondOwner,local,localAttempt))
                    try {
                        assertNull(session.inspect())
                        siblingDuration(181_000)
                        assertNull(session.inspectChecked())
                        assertEquals(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.State.STOPPED,session.state)
                        siblingDuration(180_000)
                        assertNull(session.inspectChecked())
                    } finally { session.discard() }
                    assertEquals(com.music.aria.acquisition.a0.A0V2PrivateReceiptOwner.State.DISCARDED,secondOwner.status)
                } finally { secondOwner.discard() }
            } finally {
                siblingDuration(180_000)
                // Do not recursively delete anything in this fixture root.
                assertTrue(privateCache.delete())
            }

            // Exercise the real catalog-backed orchestration, not just scoring
            // an already assembled inventory. All peer data here is synthetic.
            val raw=inventory.map { choice -> A0SoulseekSearchFile(choice.remotePath,
                choice.claim.sizeBytes,choice.claim.format,mapOf(0 to 320,1 to 180)) }
            var probes=0
            val audited=A0V2RecoveryRound.recoverCatalogAudited(request,profile,listOf(source),
                reader,edition(slots),{true}) { index,anchor,reference,current ->
                assertTrue(current())
                probes++
                com.music.aria.acquisition.a0.A0V2FolderInventoryAudit.inspect(
                    index,anchor,reference,raw,inventory)
            }
            assertEquals(1,probes)
            assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,audited.final.status)
            assertFalse(audited.authorizesTransfer)
            val unverified=A0V2RecoveryRound.recoverCatalogAudited(request,profile,listOf(source),
                reader,edition(slots.dropLast(1)),{true}) { _,_,_,_ ->
                fail("Incomplete crosswalk must not trigger a probe")
                null
            }
            assertNull(unverified.final.selectedIndex)
            val staleDuringProbe=A0V2RecoveryRound.recoverCatalogAudited(request,profile,listOf(source),
                reader,edition(slots),{true}) { index,anchor,reference,_ ->
                // Keep the IDs and order stable while changing sibling metadata.
                runBlocking {
                    dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                        trackMbid=track(1),releaseId="edition",recordingId="rec1",
                        mediumNumber=1,trackNumber=1,title="Morning",durationMs=181_000,
                        artistDisplay="Artist"))
                }
                com.music.aria.acquisition.a0.A0V2FolderInventoryAudit.inspect(
                    index,anchor,reference,raw,inventory)
            }
            assertNull(staleDuringProbe.final.selectedIndex)
            assertEquals(0,staleDuringProbe.corroborated)
            assertTrue(staleDuringProbe.evaluatedCandidates.isEmpty())
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=track(1),releaseId="edition",recordingId="rec1",
                mediumNumber=1,trackNumber=1,title="Morning",durationMs=180_000,
                artistDisplay="Artist"))
            val incomplete=A0V2RecoveryRound.evaluateCatalog(request,profile,listOf(source),
                reader,edition(slots.dropLast(1)),inventories)
            assertEquals(A0V2SelectionPolicy.Reason.INVALID_TARGET,incomplete.final.reason)
            assertNull(incomplete.final.selectedIndex)
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=track(2),releaseId="edition",recordingId="rec2",
                mediumNumber=1,trackNumber=2,title="Song",durationMs=181_000,artistDisplay="Artist"))
            assertNull(reader.prepareRecoverySiblings(target,edition(slots)))
            val stale=A0V2RecoveryRound.evaluateCatalog(request,profile,listOf(source),
                reader,edition(slots),inventories)
            assertEquals(A0V2SelectionPolicy.Reason.INVALID_TARGET,stale.final.reason)
            assertNull(stale.final.selectedIndex)
            assertNull(com.music.aria.acquisition.a0.A0V2AttemptLifecycle.previewCatalog(
                request,profile,listOf(source),reader,edition(slots),inventories).begin())
            val fresh=reader.prepareRecordingFromTrack(release,rec(2),track(2),group)!!
            dao.deleteObsoleteCatalogMusicBrainzTracks("edition",listOf(track(1),track(2),track(3)))
            assertNull(reader.prepareRecoverySiblings(fresh,edition(slots)))
        } finally { db.close() }
    }
}
