package com.music.aria

import androidx.room.Room
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionResolver
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.data.catalog.*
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
                trackNumber=1,title="Song",durationMs=180_000))
            val resolver=A0MusicBrainzAcquisitionCatalogReader(dao).resolver()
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
            assertEquals(A0CanonicalAcquisitionResolver.Status.AMBIGUOUS,resolver.resolve(intent()).status)
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",missing,"edition"))
            assertEquals(A0CanonicalAcquisitionResolver.Status.AMBIGUOUS,resolver.resolve(intent()).status)
        } finally { db.close() }
    }
}
