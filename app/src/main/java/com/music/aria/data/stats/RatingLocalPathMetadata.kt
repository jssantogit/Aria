package com.music.aria.data.stats

import com.music.aria.data.catalog.RatingBackupLocalRow
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Read-only presentation evidence from the same locally indexed paths used by
 * Symfonium's verified-path import. This is not a catalog alias or playback
 * identity. Keep edition, mix, and live qualifiers intact.
 */
internal class RatingLocalPathMetadata(rows: List<RatingBackupLocalRow>) {
    private data class Key(val title: String, val artist: String, val album: String)
    private data class Match(val row: RatingBackupLocalRow, val fileStem: String, val trackNumber: Int)

    private val byTrack = rows.mapNotNull { row ->
        val path = RatingsBackupFormat.normalizePath(row.path) ?: return@mapNotNull null
        // Don't interpret arbitrary absolute paths as a library hierarchy.
        if (path.startsWith('/')) return@mapNotNull null
        val parts = path.split('/')
        if (parts.size < 4) return@mapNotNull null
        val file = parts.last()
        val extension = file.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension !in AUDIO_EXTENSIONS) return@mapNotNull null
        val stem = file.substringBeforeLast('.')
        val numbered = NUMBERED_TRACK.matchEntire(stem) ?: return@mapNotNull null
        val number = numbered.groupValues[1].toInt().takeIf { it > 0 } ?: return@mapNotNull null
        val identity = key(numbered.groupValues[2], parts[parts.lastIndex - 2], parts[parts.lastIndex - 1])
            ?: return@mapNotNull null
        identity to Match(row, normalize(stem), number)
    }.groupBy({ it.first }, { it.second })

    internal data class Resolution(val recordingId: String?, val reason: String)

    fun resolve(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        trackNumber: Int?,
    ): Resolution {
        val identity = key(title, artist, album) ?: return Resolution(null, "path_metadata_missing")
        val matches = byTrack[identity].orEmpty()
        if (matches.isEmpty()) return Resolution(null, "path_no_match")
        val id = matches.map { it.row.recordingId }.distinct().singleOrNull()
            ?: return Resolution(null, "path_ambiguous")
        val duration = durationMs?.takeIf { it > 0L }
        if (matches.any { (row, stem, fileTrackNumber) ->
                val localTitle = row.trackTitle?.let(::normalize)?.takeIf(::knownTag)
                val localArtist = row.trackArtist?.let(::normalize)?.takeIf(::knownTag)
                val localAlbum = row.releaseTitle?.let(::normalize)?.takeIf(::knownTag)
                val localDuration = row.durationMs?.takeIf { it > 0L }
                (localTitle != null && localTitle != identity.title && localTitle != stem) ||
                    (localArtist != null && localArtist != identity.artist) ||
                    (localAlbum != null && localAlbum != identity.album) ||
                    (duration != null && localDuration != null &&
                        abs(duration.toDouble() - localDuration.toDouble()) > 2_000) ||
                    (trackNumber != null && trackNumber > 0 && fileTrackNumber != trackNumber) ||
                    (row.trackNumber != null && row.trackNumber > 0 && row.trackNumber != fileTrackNumber)
            }
        ) return Resolution(null, "path_metadata_conflict")
        return Resolution(id, "path_match")
    }

    private companion object {
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "flac", "aac", "ogg", "opus", "wav", "alac", "wma", "aiff")
        val NUMBERED_TRACK = Regex("^([0-9]{2,3})(?:[ ]+-[ ]+|[.)][ ]+|[ ]+)(.+)$")
        val WHITESPACE = Regex("\\s+")
        val UNKNOWN_TAGS = setOf("", "<unknown>", "unknown artist", "unknown album")

        fun normalize(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
            .replace(WHITESPACE, " ").lowercase(Locale.ROOT)

        fun knownTag(value: String): Boolean = value !in UNKNOWN_TAGS

        fun key(title: String, artist: String, album: String?): Key? {
            val normalizedTitle = normalize(title)
            val normalizedArtist = normalize(artist)
            val normalizedAlbum = album?.let(::normalize) ?: return null
            if (!knownTag(normalizedTitle) || !knownTag(normalizedArtist) || !knownTag(normalizedAlbum)) return null
            return Key(normalizedTitle, normalizedArtist, normalizedAlbum)
        }
    }
}
