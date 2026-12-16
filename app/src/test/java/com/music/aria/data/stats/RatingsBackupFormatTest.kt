package com.music.aria.data.stats

import com.music.aria.data.catalog.RatingBackupLocalRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class RatingsBackupFormatTest {
    private val path = "Music/Library/Artist/Album/01 Song.mp3"
    private val renamedStoragePath = "/storage/emulated/0/$path"

    private fun song(file: String, rating: Int, externalPath: String = file): String {
        val document = URLEncoder.encode("primary:$externalPath", "UTF-8").replace("+", "%20")
        return """{"externalId":"content://com.android.externalstorage.documents/tree/primary%3AMusic/document/$document","file":"$file","rating":0.0,"userRating":$rating}"""
    }

    private fun backup(songs: String, albums: String = "") =
        """[{"providerId":6,"providerUuid":"fixture","songs":[$songs],"albums":[$albums],"artists":[],"genres":[],"history":[]}]"""

    @Test fun userRatingNotProviderRatingAndAlbumRequiresMembership() {
        val parsed = RatingsBackupFormat.decode(backup(song(path, 9), """{"externalId":"Album/hash//","userRating":8}"""))
        assertEquals(0, parsed.unsupported)
        assertEquals(listOf(4.5, 4.0), parsed.ratings.map { it.value })
        val index = RatingsBackupFormat.LocalIndex(
            listOf(RatingBackupLocalRow("canonical-recording", renamedStoragePath, "canonical-album", "Album")),
        )
        assertEquals(listOf(RatingTarget("RECORDING", "canonical-recording"), RatingTarget("ALBUM", "canonical-album")),
            parsed.ratings.map(index::resolve))
    }

    @Test fun unscannedAndAmbiguousPathsNeverResolveByBareFilename() {
        val rating = RatingsBackupFormat.decode(backup(song(path, 10))).ratings.single()
        val sameName = RatingBackupLocalRow("other", "/storage/emulated/0/Music/Other/01 Song.mp3", null, null)
        assertNull(RatingsBackupFormat.LocalIndex(listOf(sameName)).resolve(rating))
        val row = RatingBackupLocalRow("one", renamedStoragePath, null, null)
        val ambiguous = RatingsBackupFormat.LocalIndex(listOf(row, row.copy(recordingId = "two")))
        assertNull(ambiguous.resolve(rating))
        assertEquals("recording_identity_ambiguous", ambiguous.resolveWithReason(rating).second)
        assertEquals("no_local_path_match", RatingsBackupFormat.LocalIndex(listOf(sameName)).resolveWithReason(rating).second)
    }

    @Test fun mismatchedSafIdentityDoesNotBindAndZeroDoesNotClear() {
        val parsed = RatingsBackupFormat.decode(backup(song(path, 8, "Music/Other.mp3") + "," + song(path, 0)))
        assertTrue(parsed.ratings.isEmpty())
        assertEquals(1, parsed.unsupported)
        assertEquals(1, parsed.unsupportedReasons["song_path_unverifiable"])
    }

    @Test fun conflictingFolderOrDuplicateAlbumIdentityIsNotGuessed() {
        val album = """{"externalId":"Album/hash//","userRating":8}"""
        val parsed = RatingsBackupFormat.decode(backup(
            song(path, 8) + "," + song("Music/Other/Album/song.mp3", 8), album,
        ))
        assertEquals(1, parsed.unsupported)
        val duplicate = RatingsBackupFormat.decode(backup(song(path, 8), "$album,$album"))
        assertEquals(2, duplicate.unsupported)
    }

    @Test fun sanitizedFolderSupportsColonButRequiresActualAlbumTitle() {
        val albumPath = "Music/Artist/Album_ Edition/01 Song.flac"
        val rating = RatingsBackupFormat.decode(backup(song(albumPath, 8),
            """{"externalId":"Album: Edition/hash//","userRating":7}""")).ratings.last()
        val row = RatingBackupLocalRow("r", "/sdcard/$albumPath", "a", "Album: Edition")
        assertEquals(RatingTarget("ALBUM", "a"), RatingsBackupFormat.LocalIndex(listOf(row)).resolve(rating))
        assertNull(RatingsBackupFormat.LocalIndex(listOf(row.copy(releaseTitle = "Wrong"))).resolve(rating))
    }

    @Test fun nativeRoundTripRemapsLocalIdAcrossDeviceAndKeepsTypedOnlineKey() {
        val input = listOf(
            PortableRating("RECORDING", 2.5, "old-recording", listOf(path), ratedAt = 123L),
            PortableRating("ALBUM", 5.0, "old-album", listOf(path), "Album", 123L),
            PortableRating("ARTIST", 4.0, "apple_music_web:br:artist:123", ratedAt = 123L),
        )
        val decoded = RatingsBackupFormat.decode(RatingsBackupFormat.encode(input)).ratings
        assertEquals(input, decoded)
        val index = RatingsBackupFormat.LocalIndex(
            listOf(RatingBackupLocalRow("new-r", renamedStoragePath, "new-a", "Album")),
        )
        assertEquals(listOf(RatingTarget("RECORDING", "new-r"), RatingTarget("ALBUM", "new-a"),
            RatingTarget("ARTIST", "apple_music_web:br:artist:123")), decoded.map(index::resolve))
    }

    @Test fun rejectsIncompleteForeignAndInvalidDocuments() {
        for (text in listOf("{}", """{"app":"aria","version":1,"settings":{},"listening":[]}""",
            """{"app":"aria","kind":"ratings","version":2,"ratings":[]}""",
            """{"app":"aria","kind":"ratings","version":1,"ratings":[{"type":"ALBUM","value":7,"id":"bad"}]}""",
            backup(song(path, 11)), "[]")) {
            assertTrue(text, runCatching { RatingsBackupFormat.decode(text) }.isFailure)
        }
    }
}
