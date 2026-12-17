package com.music.aria.download

import org.junit.Assert.*
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import org.junit.Test

class SoulseekAutoQueueAdmissionTest {
    private fun entry(id:String="rec-1",query:String="ILLIT - Magnetic")=
        SoulseekBatchPlan.Entry(id,query,"SUPER REAL ME",180)

    @Test fun optInIsSeparateFromDownloadTapAndRequiresPilotAndNetworkPolicy() {
        for (absent in 0..3) {
            val enabled=MutableList(4){true}.also{it[absent]=false}
            assertFalse(SoulseekAutoQueueAdmission.allows(
                listOf(entry()),enabled[0],enabled[1],enabled[2],enabled[3]))
        }
        assertTrue(SoulseekAutoQueueAdmission.allows(
            listOf(entry()),true,true,true,true))
    }

    @Test fun releaseMustBeBoundedAndHaveDistinctNonEmptySlots() {
        assertFalse(SoulseekAutoQueueAdmission.allows(emptyList(),true,true,true,true))
        assertFalse(SoulseekAutoQueueAdmission.allows(
            List(65){entry("rec-$it")},true,true,true,true))
        assertFalse(SoulseekAutoQueueAdmission.allows(
            listOf(entry(),entry()),true,true,true,true))
        assertTrue(SoulseekAutoQueueAdmission.allows(
            listOf(entry(),entry("rec-2","ILLIT - Lucky Girl Syndrome")),
            true,true,true,true))
    }

    @Test fun meteredPolicyRefusesAutomaticEnqueueWithSpecificReason() {
        val entries=listOf(entry())
        assertEquals(SoulseekAutoQueueAdmission.Refusal.NETWORK_RESTRICTED,
            SoulseekAutoQueueAdmission.refusal(entries,true,true,true,false))
        assertFalse(SoulseekAutoQueueAdmission.allows(entries,true,true,true,false))
        assertNull(SoulseekAutoQueueAdmission.refusal(entries,true,true,true,true))
    }

    @Test fun duplicateIdsAndMalformedMetadataHaveDifferentRefusalReasons() {
        assertEquals(SoulseekAutoQueueAdmission.Refusal.DUPLICATE_TRACK_IDS,
            SoulseekAutoQueueAdmission.refusal(
                listOf(entry(),entry()),true,true,true,true))
        assertEquals(SoulseekAutoQueueAdmission.Refusal.INVALID_TRACK_METADATA,
            SoulseekAutoQueueAdmission.refusal(
                listOf(entry(query=" ")),true,true,true,true))
    }

    @Test fun explicitCanonicalNamespacesCannotDowngradeToLegacyEntries() {
        val marked=listOf(
            "musicbrainz:recording:11111111-1111-4111-8111-111111111111",
            "catalog:RECORDING:11111111-1111-4111-8111-111111111111",
            "bitchord://canonical?recordingId=synthetic",
            " BITCHORD://CANONICAL ",
            "catalog:",
            "musicbrainz:release:11111111-1111-4111-8111-111111111111",
            "musicbrainz:track:11111111-1111-4111-8111-111111111111",
            "itunes:br:track:123",
            "itunes:br:album:456",
            "apple_music_web:br:song:123",
            "apple_music_web:br:album:456",
            "discogs:release:123",
            " DISCOGS:MASTER:456 ",
            "Aria://Canonical?recordingId=synthetic",
            "itunes:",
            "apple_music_web:",
        )
        for(key in marked) {
            assertTrue(SoulseekBatchPlan.requiresCanonicalPreparation(key))
            assertFalse(entry(id=key).canonicalMetadataMatches())
            assertEquals(SoulseekAutoQueueAdmission.Refusal.INVALID_TRACK_METADATA,
                SoulseekAutoQueueAdmission.refusal(listOf(entry(id=key)),true,true,true,true))
        }
        for(key in listOf("rec-1","src:provider::track",
            "11111111-1111-4111-8111-111111111111")) {
            assertFalse(SoulseekBatchPlan.requiresCanonicalPreparation(key))
            assertTrue(entry(id=key).canonicalMetadataMatches())
        }
        assertFalse(SoulseekBatchPlan.requiresCanonicalPreparation(null))
    }

    @Test fun displayHintsCannotSmuggleAProviderCatalogIdentityIntoLegacyQueue() {
        val entries=listOf(entry(),entry("rec-2"))
        val song=com.music.aria.data.model.Song(
            videoId="rec-1",title="Magnetic",artist="ILLIT",thumbnailUrl=null,
            albumName="SUPER REAL ME",
        )
        assertTrue(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,emptyList()))
        assertTrue(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,listOf(song)))
        assertTrue(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,
            listOf(song,song.copy(videoId="rec-2"))))
        assertFalse(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,listOf(song,song)))
        assertFalse(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,
            listOf(song.copy(videoId="unrelated"))))
        for(key in listOf("itunes:br:album:101","apple_music_web:br:song:201",
            "discogs:release:123","musicbrainz:release:malformed","aria://canonical")) {
            assertFalse(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,
                listOf(song.copy(albumId=key))))
            assertFalse(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,
                listOf(song.copy(localUri=key))))
        }
        assertTrue(SoulseekAutoQueueAdmission.allowsSourceSongs(entries,
            listOf(song.copy(localUri="bitchord://source?id=local"))))
    }

    @Test fun nativeRouteRequiresCapturedGenerationAndExactPreparedEditionSlots() {
        val route="itunes:br:album:123"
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
            "44444444-4444-4444-8444-444444444444","Fixture Artist - Fixture Song",
            intent,mediumNumber=1,trackNumber=1)
        val exact=checkNotNull(SoulseekBatchPlan.fromPrepared(prepared))
        assertTrue(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,listOf(exact)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,null,listOf(exact)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,emptyList()))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,listOf(entry())))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,
            listOf(exact.copy(query="Fixture Artist - Different Song"))))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,
            listOf(exact,entry())))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute("discogs:master:123",0L,
            listOf(exact)))
        assertTrue(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(null,null,listOf(entry())))
        val mbRoute="musicbrainz:release:22222222-2222-4222-8222-222222222222"
        val direct=exact.copy(directMusicBrainzSource=true)
        assertTrue(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(mbRoute,0L,listOf(direct)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(mbRoute,0L,listOf(exact)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(null,0L,listOf(direct)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(route,0L,listOf(direct)))
        assertFalse(SoulseekAutoQueueAdmission.allowsNativeEditionRoute(
            "musicbrainz:release:99999999-9999-4999-8999-999999999999",0L,listOf(direct)))
    }

    @Test fun malformedIntentMetadataNeverEntersTheServiceQueue() {
        val invalid=listOf(
            entry(query=" "),
            entry(query="Magnetic"),
            entry(query="ILLIT - ---"),
            entry(query="--- - Magnetic"),
            entry(query="a".repeat(121)),
            entry(id=""),
            entry(id="a".repeat(181)),
            entry(query="ILLIT\u0000 Magnetic"),
            entry().copy(album="x".repeat(121)),
            entry().copy(album="Album\u202e"),
            entry().copy(album=" "),
            entry(query="ILLIT - Song\u200b"),
            entry().copy(durationSeconds=14),
            entry().copy(durationSeconds=7201),
        )
        for (item in invalid) assertFalse(SoulseekAutoQueueAdmission.allows(
            listOf(item),true,true,true,true))
    }
}
