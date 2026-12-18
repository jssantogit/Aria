package com.music.aria.data.stats

import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.listening.PreparedCatalogRelease
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Both the backup's verified path and the source row must independently name the complete edition/track. */
internal object SymfoniumCatalogRatingEvidence {
    private val whitespace = Regex("\\s+")
    private val extensions = setOf("mp3", "m4a", "flac", "aac", "ogg", "opus", "wav", "alac", "wma", "aiff")
    private val numberedTrack = Regex("^([0-9]{2,3})(?:[ ]+-[ ]+|[.)][ ]+|[ ]+)(.+)$")
    private val numberedDisc = Regex("^(?:cd|disc|disk)[ ]*0?([1-9][0-9]?)$", RegexOption.IGNORE_CASE)
    private val placeholders = setOf("", "<unknown>", "unknown artist", "unknown album")

    fun identityText(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFC).replace(whitespace, " ").lowercase(Locale.ROOT)

    fun matchKey(title: String, artist: String, album: String?): String? {
        val parts = listOf(title, artist, album ?: return null).map(::identityText)
        if (parts.any { it in placeholders || it.length > 1_024 }) return null
        // Length framing means punctuation, accents and edition suffixes are
        // never removed or confused with a key separator.
        return digest(parts.joinToString("") { "${it.length}:$it" })
    }

    internal data class TrackPosition(val title: String, val disc: Int, val track: Int)

    private data class FolderTrack(
        val folder: String, val artist: String, val album: String, val title: String,
        val track: Int, val disc: Int?, val pathKey: String,
    )

    // Ephemeral names only. Neither a filesystem path nor a score is exposed.
    internal data class PlaylistHint(
        val artist: String,
        val album: String,
        val tracks: List<TrackPosition>,
        val ratedKeys: Set<Pair<String, String>> = emptySet(),
    ) {
        override fun toString(): String = "PlaylistHint(tracks=${tracks.size})"
    }

    fun playlistHints(verifiedPaths: List<Pair<String, Boolean>>): List<PlaylistHint> =
        verifiedPaths.groupBy { folderOf(it.first) }.values.mapNotNull { files ->
            if (files.size !in 1..250 || files.none { it.second }) return@mapNotNull null
            val rows = files.map { folderTrack(it.first) ?: return@mapNotNull null }
            val first = rows.first()
            if (rows.any { it.disc == null } && rows.any { it.disc != null }) return@mapNotNull null
            val tracks = rows.map { TrackPosition(it.title, it.disc ?: 1, it.track) }
                .sortedWith(compareBy({ it.disc }, { it.track }))
            if (tracks.distinctBy { it.disc to it.track }.size != tracks.size ||
                tracks.any { matchKey(it.title, first.artist, first.album) == null }) return@mapNotNull null
            val keys = rows.zip(files).mapNotNullTo(hashSetOf()) { (row, file) ->
                if (!file.second) null else matchKey(row.title, row.artist, row.album)?.let { it to row.pathKey }
            }
            if (keys.isEmpty()) return@mapNotNull null
            PlaylistHint(first.artist, first.album, tracks, keys)
        }.groupBy { identityText(it.artist) to identityText(it.album) }.values.mapNotNull { it.singleOrNull() }

    private fun folderOf(path: String): String {
        val directory = path.substringBeforeLast('/')
        return if (numberedDisc.matches(directory.substringAfterLast('/')))
            directory.substringBeforeLast('/') else directory
    }

    /** The input set contains independently verified file paths, rated or not. */
    fun prepareReleases(paths: Collection<String>): List<PreparedCatalogRelease> {
        // Group by physical directory before validating a track. An unsupported
        // filename in that directory must veto the whole folder, not disappear
        // and leave an apparently complete ordered subset.
        return paths.distinct().groupBy(::folderOf).values.mapNotNull { folderPaths ->
            if (folderPaths.size !in 1..250) return@mapNotNull null
            val rows = folderPaths.map { folderTrack(it) ?: return@mapNotNull null }
            if (rows.any { it.disc == null } && rows.any { it.disc != null }) return@mapNotNull null
            val first = rows.first()
            if (rows.any { it.folder != first.folder || it.artist != first.artist || it.album != first.album })
                return@mapNotNull null
            val ordered = rows.sortedWith(compareBy({ it.disc ?: 1 }, { it.track }))
            val signature = releaseKey(first.artist, first.album,
                ordered.map { TrackPosition(it.title, it.disc ?: 1, it.track) }) ?: return@mapNotNull null
            PreparedCatalogRelease(digest(first.folder), signature, ordered.joinToString("") { it.pathKey })
        }
    }

    /** Requires the source order to describe every position starting at disc/track 1. */
    fun releaseKey(artist: String, album: String, ordered: List<TrackPosition>): String? {
        if (ordered.size !in 1..250 || matchKey("release", artist, album) == null) return null
        var disc = 1
        var track = 1
        for ((title, actualDisc, actualTrack) in ordered) {
            if (actualDisc == disc + 1 && actualTrack == 1 && track > 1) {
                disc++
                track = 1
            }
            if (actualDisc != disc || actualTrack != track || matchKey(title, artist, album) == null) return null
            track++
        }
        return digest(frame(listOf("aria-release-1", identityText(artist), identityText(album)) +
            ordered.flatMap { listOf(it.disc.toString(), it.track.toString(), identityText(it.title)) }))
    }

    private fun frame(parts: List<String>) = parts.joinToString("") { "${it.length}:$it" }

    /** Only use the path already validated against the Symfonium SAF document ID. */
    fun fromVerifiedPath(path: String, value: Double): PreparedCatalogRating? {
        if (!RatingsBackupFormat.validScore(value)) return null
        val row = folderTrack(path) ?: return null
        val identity = matchKey(row.title, row.artist, row.album) ?: return null
        return PreparedCatalogRating(identity, row.pathKey, row.track, row.disc, value)
    }

    private fun folderTrack(path: String): FolderTrack? {
        val normalized = RatingsBackupFormat.normalizePath(path)?.takeUnless { it.startsWith('/') } ?: return null
        val parts = normalized.split('/')
        val file = parts.last()
        if (file.substringAfterLast('.', "").lowercase(Locale.ROOT) !in extensions) return null
        val track = numberedTrack.matchEntire(file.substringBeforeLast('.')) ?: return null
        val trackNumber = track.groupValues[1].toInt().takeIf { it > 0 } ?: return null
        val disc = parts.getOrNull(parts.lastIndex - 1)?.let {
            numberedDisc.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull()
        }
        val albumIndex = parts.lastIndex - if (disc == null) 1 else 2
        if (albumIndex < 2) return null
        return FolderTrack(parts.take(albumIndex + 1).joinToString("/"), parts[albumIndex - 1],
            parts[albumIndex], track.groupValues[2], trackNumber, disc, digest(normalized))
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
