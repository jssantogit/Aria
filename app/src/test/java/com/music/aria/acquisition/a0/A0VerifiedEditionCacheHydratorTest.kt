package com.music.aria.acquisition.a0

import androidx.room.Room
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class A0VerifiedEditionCacheHydratorTest {
    private val release="541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group="529f87a1-1081-48a4-8ee1-3c08de229858"
    private val track="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val recording="e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()

    private fun db()=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),
        CanonicalCatalogDatabase::class.java).allowMainThreadQueries().build()

    private fun graph()=MusicBrainzCatalogReleaseDetail(
        release,group,"Fixture Album","Fixture Artist","KR","2024-03-25",
        listOf(MusicBrainzCatalogTrack(track,recording,"Fixture Song",1,1,120_000,
            artistDisplay="Fixture Artist")),
        hasCompleteTracklist=true,status="Official",barcode="8801234567890",
        artistCreditNames=listOf("Fixture Artist"),
        completeness=MusicBrainzReleaseJsonCompleteness(true,true,true),
    )

    private fun proof():A0ProviderEditionProof.Preview {
        val key=A0ProviderEditionProof.Key(A0ProviderEditionProof.Provider.ITUNES,"br","itunes:br:album:101")
        val source=A0ProviderEditionProof.Source(key,"fixture",true,listOf(
            A0ProviderEditionProof.SourceSlot("itunes:br:track:201",1,1,"Fixture Song")))
        val slot=A0ProviderEditionProof.CanonicalSlot(track,recording,1,1,
            A0ProviderEditionProof.SlotFacts("Fixture Song","Fixture Artist",120_000))
        val canonical=A0ProviderEditionProof.Canonical(release,group,listOf(slot),"Fixture Album")
        val crosswalk=A0ProviderEditionProof.Crosswalk(key,"fixture",release,group,listOf(
            A0ProviderEditionProof.Claim(source.slots.single().key,slot,
                A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT)))
        return checkNotNull(A0ProviderEditionProof.evaluate(source,canonical,crosswalk))
    }

    @Test fun coldCacheCanImportExactVerifiedEditionAndExistingContradictionIsNeverRewritten()=runBlocking {
        val database=db()
        try {
            val dao=database.catalogDao()
            val hydrator=A0VerifiedEditionCacheHydrator(database)
            val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
            val proof=proof()
            assertNull(reader.prepareProviderEditionBatch(proof,quality){true})
            val first=checkNotNull(hydrator.prepare(proof,graph(),quality){true})
            assertEquals(1,first.trackCount)
            assertFalse(first.authorizesTransfer)
            assertFalse(first.authorizesPublication)
            val releaseId=checkNotNull(dao.entityIdForExternalIdentity("musicbrainz","release",release))
            assertEquals("Official",dao.musicBrainzReleaseEnrichment(releaseId)?.status)
            assertTrue(reader.revalidateProviderEditionBatch(first,proof){true})
            val original=checkNotNull(dao.catalogMusicBrainzTrack(track))
            dao.upsertCatalogMusicBrainzTrack(original.copy(title="Contradictory existing title"))
            assertNull(hydrator.prepare(proof,graph(),quality){true})
            assertEquals("Contradictory existing title",dao.catalogMusicBrainzTrack(track)?.title)
            assertFalse(reader.revalidateProviderEditionBatch(first,proof){true})
            dao.upsertCatalogMusicBrainzTrack(original)
            assertFalse(reader.revalidateProviderEditionBatch(first,proof){true})
            assertNotNull(hydrator.prepare(proof,graph(),quality){true})
            assertEquals(releaseId,dao.entityIdForExternalIdentity("musicbrainz","release",release))
        }finally {database.close()}
    }

    @Test fun contradictionOrRevocationBeforeCommitLeavesNoNewIdentities()=runBlocking {
        val database=db()
        try {
            val dao=database.catalogDao()
            val hydrator=A0VerifiedEditionCacheHydrator(database)
            val proof=proof()
            assertNull(hydrator.prepare(proof,graph().copy(status="Bootleg"),quality){true})
            assertNull(hydrator.prepare(proof,graph().copy(title="Wrong album"),quality){true})
            assertNull(hydrator.prepare(proof,graph().copy(tracks=graph().tracks.map {
                it.copy(durationMs=120_001)
            }),quality){true})
            assertNull(hydrator.prepare(proof,graph(),quality){false})
            var checks=0
            assertNull(hydrator.prepare(proof,graph(),quality){++checks<3})
            assertEquals(3,checks)
            assertNull(dao.entityIdForExternalIdentity("musicbrainz","release",release))
            assertNull(dao.entityIdForExternalIdentity("musicbrainz","release-group",group))
            assertNull(dao.entityIdForExternalIdentity("musicbrainz","recording",recording))
            assertNull(dao.catalogMusicBrainzTrack(track))
            // A cancellation after nested index writes rolls back the same transaction.
            checks=0
            try {
                hydrator.prepare(proof,graph(),quality) {
                    if(++checks==3)throw CancellationException("revoked")
                    true
                }
                fail("Cancellation must propagate")
            }catch(_:CancellationException) {}
            assertNull(dao.entityIdForExternalIdentity("musicbrainz","release",release))
            assertNull(dao.entityIdForExternalIdentity("musicbrainz","recording",recording))
            assertNull(dao.catalogMusicBrainzTrack(track))
            assertNotNull(hydrator.prepare(proof,graph(),quality){true})
        }finally {database.close()}
    }
}
