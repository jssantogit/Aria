package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

/** Issue #172: every acquisition intent must be explicitly manual, no YT fallback. */
class SoulseekDownloadRoutingTest {
    @Test fun canonicalDownloadOptOutBlocksManualSearchDespiteLegacyPilotAvailability() {
        assertEquals(SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("Artist", "Track", 1, true,
                providerAuthorized = false))
        assertNull(SoulseekDownloadRouting.prepareManual(
            artist = "Artist", title = "Track", count = 1, pilotAvailable = true,
            providerAuthorized = false))
    }

    @Test fun albumFallbackUsesOnlyConfirmedSongOrReleaseContexts() {
        assertEquals("SUPER REAL ME",SoulseekDownloadRouting.albumHint(
            songAlbum="SUPER REAL ME",playingAlbum="OTHER",targetAlbum="BAD",
            samePlayingTrack=true,fromAlbum=true))
        assertEquals("Thriller",SoulseekDownloadRouting.albumHint(
            songAlbum=null,playingAlbum="Thriller",targetAlbum=null,
            samePlayingTrack=true,fromAlbum=false))
        assertEquals("BE",SoulseekDownloadRouting.albumHint(
            songAlbum=null,playingAlbum=null,targetAlbum="BE",
            samePlayingTrack=false,fromAlbum=true))
        assertNull(SoulseekDownloadRouting.albumHint(
            songAlbum=null,playingAlbum="Wrong record",targetAlbum="Playlist name",
            samePlayingTrack=false,fromAlbum=false))
    }

    @Test fun oneTrackOpensManualSoulseekSearch() {
        assertEquals(
            SoulseekDownloadRouting.Decision.ManualSearch("NewJeans - OMG"),
            SoulseekDownloadRouting.route("NewJeans", "OMG", 1, true, providerAuthorized = true)
        )
    }

    @Test fun releaseAndUnavailablePilotFailClosed() {
        assertEquals(
            SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("Artist", "Track", 1, false, providerAuthorized = true)
        )
    }

    @Test fun albumAndPlaylistNeverStartBulkDownloads() {
        for (count in listOf(0, 2, 40)) {
            assertEquals(
                SoulseekDownloadRouting.Decision.BulkNotSupported,
                SoulseekDownloadRouting.route("Artist", "Track", count, true, providerAuthorized = true)
            )
        }
    }

    @Test fun malformedOrEmptyIdentityDoesNotReachP2P() {
        assertEquals(
            SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("", "", 1, true, providerAuthorized = true)
        )
        assertEquals(
            SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("Artist", "\u0000", 1, true, providerAuthorized = true)
        )
    }

    @Test fun queryIsSanitizedAndBounded() {
        val query = SoulseekDownloadRouting.route(
            "A".repeat(400), "Song", 1, true, providerAuthorized = true
        ) as SoulseekDownloadRouting.Decision.ManualSearch
        assertTrue(query.query.length <= 120)
        assertTrue(query.query.contains("Song"))
        assertEquals(
            SoulseekDownloadRouting.Decision.ManualSearch("Artist - Track"),
            SoulseekDownloadRouting.route("Artist\n", "Track", 1, true, providerAuthorized = true)
        )
    }

    @Test fun musicPlaceholderIsNeverSentAsAnArtist() {
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("Magnetic"),
            SoulseekDownloadRouting.route("Música", "Magnetic", 1, true, providerAuthorized = true))
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("Magnetic"),
            SoulseekDownloadRouting.route("Music", "Magnetic", 1, true, providerAuthorized = true))
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("Magnetic"),
            SoulseekDownloadRouting.route("Unknown Artist", "Magnetic", 1, true, providerAuthorized = true))
    }

    @Test fun preferRealCreditedArtistOverGenericDisplayCategory() {
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("ILLIT - Magnetic"),
            SoulseekDownloadRouting.route(
                "Música", "Magnetic", 1, true,
                creditedArtists=listOf("ILLIT"), providerAuthorized = true
            ))
    }

    @Test fun missingArtistStillAllowsManualTitleOnlySearchWithoutInventingCredit() {
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("Magnetic"),
            SoulseekDownloadRouting.route("", "Magnetic", 1, true, providerAuthorized = true))
        assertEquals(SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("ILLIT", "", 1, true, providerAuthorized = true))
        assertEquals(SoulseekDownloadRouting.Decision.ManualSearch("ILLIT - Magnetic"),
            SoulseekDownloadRouting.route("ILLIT", "Magnetic", 1, true, providerAuthorized = true))
    }

    @Test fun durationHintIsBoundedAndNeverMistakenForArtist() {
        assertEquals(161,SoulseekDownloadRouting.durationSeconds("2:41"))
        assertEquals(3661,SoulseekDownloadRouting.durationSeconds("1:01:01"))
        assertNull(SoulseekDownloadRouting.durationSeconds("unknown"))
        assertNull(SoulseekDownloadRouting.durationSeconds("999:00"))
        assertNull(SoulseekDownloadRouting.durationSeconds("0:03"))
    }

    @Test fun preparedManualSearchKeepsUnverifiedAlbumWithoutInventingMbids() {
        val prepared = SoulseekDownloadRouting.prepareManual(
            artist = "Música", title = "Magnetic", count = 1,
            pilotAvailable = true, creditedArtists = listOf("ILLIT"), providerAuthorized = true,
            requestedAlbum = "Super Real Me", expectedDurationSeconds = 161,
        )
        assertNotNull(prepared)
        assertEquals("ILLIT - Magnetic", prepared!!.query)
        assertEquals("Super Real Me", prepared.snapshot.requestedAlbum)
        assertEquals(listOf("ILLIT"), prepared.snapshot.artistCredits)
        assertNull(prepared.snapshot.ids)
        assertEquals(161, prepared.snapshot.expectedDurationSeconds)
        assertEquals(
            com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent.Origin.MANUAL_QUERY,
            prepared.snapshot.origin,
        )
        assertFalse(prepared.toString().contains("ILLIT"))
    }

    @Test fun bulkOrUnavailableFlowCannotCreatePreparedManualContext() {
        assertNull(SoulseekDownloadRouting.prepareManual(
            artist = "ILLIT", title = "Magnetic", count = 5, pilotAvailable = true, providerAuthorized = true,
        ))
        assertNull(SoulseekDownloadRouting.prepareManual(
            artist = "ILLIT", title = "Magnetic", count = 1, pilotAvailable = false, providerAuthorized = true,
        ))
    }


    @Test fun automaticQueryPreservesCompleteLongTitleAndVersion() {
        val title="A descriptive song title with enough words to exceed sixty characters (Live)"
        assertEquals("Artist - $title",SoulseekDownloadRouting.automaticQuery("Artist",title,true))
        assertNull(SoulseekDownloadRouting.automaticQuery("Artist","X".repeat(121)+" (Live)",true))
        assertNull(SoulseekDownloadRouting.automaticQuery("Artist","界".repeat(60),true))
    }

    @Test fun automaticQueryRefusesUnknownOrAmbiguousStructuredIdentity() {
        assertNull(SoulseekDownloadRouting.automaticQuery("Unknown Artist","Track",true))
        assertNull(SoulseekDownloadRouting.automaticQuery("Artist - Other","Track",true))
        assertNull(SoulseekDownloadRouting.automaticQuery("Artist","---",true))
        assertNull(SoulseekDownloadRouting.automaticQuery("Artist","Song\u202e",true))
        assertEquals("ILLIT - Magnetic",SoulseekDownloadRouting.automaticQuery(
            "Music","Magnetic",true,listOf("ILLIT")))
        assertEquals("Artist - Song - Live",SoulseekDownloadRouting.automaticQuery("Artist","Song - Live",true))
    }


    @Test fun automaticAlbumHintNeverTruncatesOrDiscardsAuthoritativeMetadata() {
        val album="A".repeat(120)+" (Remastered)"
        assertEquals(album,SoulseekDownloadRouting.automaticAlbumHint(
            album,"Other","Different release",true,true))
        val unsafe="Album\u202e"
        assertEquals(unsafe,SoulseekDownloadRouting.automaticAlbumHint(
            unsafe,"Other","Different release",true,true))
        assertEquals("  \n",SoulseekDownloadRouting.automaticAlbumHint(
            "  \n","Other",null,true,false))
        assertEquals("Release",SoulseekDownloadRouting.automaticAlbumHint(
            " ",null,"Release",false,true))
        assertNull(SoulseekDownloadRouting.automaticAlbumHint(
            null,"Wrong track","Playlist",false,false))
    }

}
