package com.music.aria.data.stats

import com.music.aria.data.listening.PreparedCatalogRating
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

    /** Only use the path already validated against the Symfonium SAF document ID. */
    fun fromVerifiedPath(path: String, value: Double): PreparedCatalogRating? {
        if (!RatingsBackupFormat.validScore(value)) return null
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
        // Require library-root context besides artist, album and file.
        if (albumIndex < 2) return null
        val identity = matchKey(track.groupValues[2], parts[albumIndex - 1], parts[albumIndex]) ?: return null
        return PreparedCatalogRating(identity, digest(normalized), trackNumber, disc, value)
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
