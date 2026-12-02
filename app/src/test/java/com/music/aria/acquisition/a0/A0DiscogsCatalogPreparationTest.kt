package com.music.aria.acquisition.a0

import androidx.room.Room
import com.music.aria.data.catalog.*
import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class A0DiscogsCatalogPreparationTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val tracks = listOf("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
    private val recordings = listOf("e614e432-ca77-41c1-82c1-4e3a24ebbb0c",
        "3e619ba2-34f0-4649-83d8-05483e2fabe5")
    private val titles = listOf("First","Second")
    private val link = DiscogsLink(DiscogsKind.RELEASE,123)
    private val barcode = "8801234567890"

    private fun policy(discogs: Boolean = true) = ProviderCapabilityPolicy(
        descriptors = listOf(
            ProviderDescriptor(BuiltInProviderKeys.DISCOGS,
                setOf(ProviderCapability.EDITION_METADATA), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.IDENTITY),
                ProviderReadiness.READY),
        ),
        choices = mapOf(
            ProviderCapability.EDITION_METADATA to listOf(ProviderChoice(BuiltInProviderKeys.DISCOGS,discogs,0)),
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ,true,0)),
            ProviderCapability.IDENTITY to listOf(ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ,true,0)),
        ),
    )

    private fun record(extra: Boolean = false, count: Int = 2): DiscogsRecord {
        val rows = titles.take(count).mapIndexed { i,title ->
            """{"type_":"track","position":"${i+1}","title":"$title","duration":"2:00"}"""
        }.joinToString(",")
        val hidden = if(extra) """,{"type_":"heading","title":"CD"}""" else ""
        return checkNotNull(DiscogsRecordParser.parse(link,"""
            {"id":123,"title":"Fixture Album","artists":[{"id":321,"name":"Fixture Artist"}],
              "country":"Brazil","year":2024,
              "identifiers":[{"type":"Barcode","value":"$barcode"}],
              "formats":[{"name":"CD","descriptions":["Album"]}],
              "tracklist":[$rows$hidden]}
        """.trimIndent()))
    }

    private fun mb() = MusicBrainzCatalogReleaseDetail(
        release,group,"Fixture Album","Fixture Artist","BR","2024-03-25",
        titles.mapIndexed { i,title -> MusicBrainzCatalogTrack(tracks[i],recordings[i],title,1,i+1,
            120000,artistDisplay="Fixture Artist") },
        completeness=MusicBrainzReleaseJsonCompleteness(true,true,true),
        hasCompleteTracklist=true,status="Official",barcode=barcode,
        artistCreditNames=listOf("Fixture Artist"),editionFormats=listOf("CD"),
    )

    private fun hit() = MusicBrainzReleaseHit(release,"Fixture Album","BR","2024-03-25",
        "Fixture Artist",status="Official",releaseGroupMbid=group)

    private suspend fun populate(dao: CanonicalCatalogDao, count: Int = 2) {
        dao.upsertRelease(ReleaseEntity("edition","Fixture Album","Fixture Artist",null))
        dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group","Fixture Album","Fixture Artist","Album",null))
        dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",release,"edition"))
        dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release-group",group,"group"))
        dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group","edition"))
        dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
            releaseId="edition",mbid=release,title="Fixture Album",artistDisplay="Fixture Artist",
            releaseDate=null,country=null,status="Official",fetchedAtEpochMs=1L,
        ))
        titles.take(count).forEachIndexed { i,title ->
            val rec="rec-$i"
            dao.upsertRecording(RecordingEntity(rec,title,"Fixture Artist",120000))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",recordings[i],rec))
            dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                trackMbid=tracks[i],releaseId="edition",recordingId=rec,mediumNumber=1,trackNumber=i+1,
                title=title,durationMs=120000,artistDisplay="Fixture Artist",
            ))
        }
    }

    @Test fun noPermissionOrIncompleteNativeRowsPreventAllDiscovery() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            populate(db.catalogDao())
            val gate=ProviderPolicyGate(policy(false))
            var extra=true
            var total=2
            var linked:DiscogsRelationResult=DiscogsRelationResult.NoLink
            var nativeCalls=0
            var searchCalls=0
            var graphCalls=0
            var relationCalls=0
            val resolver=A0DiscogsCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(db.catalogDao()),
                lookup={ id -> assertEquals(123L,id); nativeCalls++; DiscogsLookupResult.Found(record(extra)) },
                searchPage={ code,limit,offset ->
                    assertEquals(barcode,code); assertEquals(12,limit); assertEquals(0,offset)
                    searchCalls++
                    MusicBrainzCatalogSearchResult.Success(MusicBrainzCatalogPage(listOf(hit()),total,offset))
                },
                lookupRelease={ id -> assertEquals(release,id); graphCalls++; MusicBrainzCatalogGraphResult.Success(mb()) },
                relation={ id -> assertEquals(release,id); relationCalls++; linked },
                gate={gate},
            )
            assertNull(resolver.prepare(123,"denied",{true}))
            assertEquals(0,nativeCalls)
            gate.replace(policy())
            assertNull(resolver.prepare(123,"hidden",{true}))
            assertEquals(1,nativeCalls)
            assertEquals(0,searchCalls)
            extra=false
            assertNull(resolver.prepare(123,"incomplete",{true}))
            assertEquals(1,searchCalls)
            assertEquals(0,graphCalls)
            total=1
            assertNull(resolver.prepare(123,"unlinked",{true}))
            assertEquals(1,graphCalls)
            assertEquals(1,relationCalls)
            linked=DiscogsRelationResult.Linked(link)
            val preview=checkNotNull(resolver.prepare(123,"exact",{true}))
            assertEquals(2,preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate())
            linked=DiscogsRelationResult.Linked(DiscogsLink(DiscogsKind.RELEASE,456))
            assertFalse(preview.revalidate())
            linked=DiscogsRelationResult.Linked(link)
            assertFalse(preview.revalidate())
            assertEquals(6,nativeCalls)
            assertEquals(4,relationCalls)
        }finally { db.close() }
    }

    @Test fun singleFlatNativeReleaseRemainsAnExactPreview() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val gate=ProviderPolicyGate(policy())
            assertNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            val resolver=A0DiscogsCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(db.catalogDao()),
                lookup={DiscogsLookupResult.Found(record(count=1))},
                searchPage={_,_,offset -> MusicBrainzCatalogSearchResult.Success(
                    MusicBrainzCatalogPage(listOf(hit()),1,offset))},
                lookupRelease={MusicBrainzCatalogGraphResult.Success(mb().copy(tracks=mb().tracks.take(1)))},
                relation={DiscogsRelationResult.Linked(link)},
                gate={gate},
                hydrateMissing=A0VerifiedEditionCacheHydrator(db),
            )
            val preview=checkNotNull(resolver.prepare(123,"single",{true}))
            assertNotNull(db.catalogDao().entityIdForExternalIdentity("musicbrainz","release",release))
            assertEquals(1,preview.trackCount)
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertTrue(preview.revalidate())
        }finally { db.close() }
    }

    @Test fun localTrackCorrectionAndProviderRevokeDoNotRestorePreview() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
            CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()
        try {
            val dao=db.catalogDao()
            populate(dao)
            val gate=ProviderPolicyGate(policy())
            var calls=0
            val resolver=A0DiscogsCatalogPreparation(
                A0MusicBrainzAcquisitionCatalogReader(dao),
                lookup={calls++;DiscogsLookupResult.Found(record())},
                searchPage={_,_,offset -> MusicBrainzCatalogSearchResult.Success(
                    MusicBrainzCatalogPage(listOf(hit()),1,offset))},
                lookupRelease={MusicBrainzCatalogGraphResult.Success(mb())},
                relation={DiscogsRelationResult.Linked(link)},
                gate={gate},
            )
            val preview=checkNotNull(resolver.prepare(123,"local",{true}))
            val slot=checkNotNull(dao.catalogMusicBrainzTrack(tracks[1]))
            dao.upsertCatalogMusicBrainzTrack(slot.copy(artistDisplay="Wrong artist"))
            assertFalse(preview.revalidate())
            dao.upsertCatalogMusicBrainzTrack(slot)
            assertFalse(preview.revalidate())
            val second=checkNotNull(resolver.prepare(123,"provider",{true}))
            gate.replace(policy(false))
            gate.replace(policy())
            assertFalse(second.revalidate())
            assertEquals(3,calls)
        }finally { db.close() }
    }
}
