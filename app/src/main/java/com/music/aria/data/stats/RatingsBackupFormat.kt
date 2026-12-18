package com.music.aria.data.stats

import com.music.aria.data.catalog.RatingBackupLocalRow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import java.util.Locale

/** Independent ratings-only document. Never interpreted as a settings restore. */
@Serializable
internal data class RatingsBackupFile(
    val app: String = "aria",
    val version: Int = 1,
    val kind: String = "ratings",
    val ratings: List<PortableRating>,
)

@Serializable
internal data class PortableRating(
    val type: String,
    val value: Double,
    val id: String? = null,
    val paths: List<String> = emptyList(),
    val albumTitle: String? = null,
    val ratedAt: Long? = null,
)

internal data class ParsedRatings(
    val ratings: List<PortableRating>,
    val unsupported: Int = 0,
    val unsupportedReasons: Map<String, Int> = emptyMap(),
    val symfonium: Boolean = false,
    val preparedCatalogReleases: List<com.music.aria.data.listening.PreparedCatalogRelease> = emptyList(),
    // Transient hints are derived only from independently verified SAF paths.
    // ParsedRatings is never serialized to a preference, log, or worker.
    val onlineReleaseHints: List<SymfoniumCatalogRatingEvidence.PlaylistHint> = emptyList(),
)
internal data class RatingTarget(val type: String, val id: String)

internal object RatingsBackupFormat {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val entityTypes = setOf("RECORDING", "ALBUM", "ARTIST", "DISPLAY_ARTIST", "RELEASE_GROUP", "PLAYLIST")
    private const val MAX_RATINGS = 100_000

    fun encode(ratings: List<PortableRating>): String =
        json.encodeToString(RatingsBackupFile.serializer(), RatingsBackupFile(ratings = ratings))

    fun decode(text: String): ParsedRatings {
        return when (val root = json.parseToJsonElement(text)) {
            is JsonArray -> decodeSymfonium(root)
            is JsonObject -> {
                require(root.string("app") == "aria" && root.string("kind") == "ratings" &&
                    root.integer("version") == 1 && root["ratings"] is JsonArray) {
                    "Not a supported Aria ratings backup"
                }
                val ratings = json.decodeFromString(RatingsBackupFile.serializer(), text).ratings
                require(ratings.size <= MAX_RATINGS && ratings.all { rating ->
                    rating.type in entityTypes && validScore(rating.value) &&
                        rating.id?.let { it.isNotBlank() && it == it.trim() && it.length <= 256 } == true &&
                        rating.paths.all { normalizePath(it) != null } &&
                        (rating.ratedAt == null || rating.ratedAt >= 0L)
                }) { "Invalid ratings backup entries" }
                ParsedRatings(ratings)
            }
            else -> error("Not a supported ratings backup")
        }
    }

    /** Metadata-only pass for explicitly opened archives. Ratings and SAF URIs do not leave here. */
    fun symfoniumPlaylistHints(text: String): List<SymfoniumCatalogRatingEvidence.PlaylistHint> {
        val providers = json.parseToJsonElement(text) as? JsonArray
            ?: error("Not a Symfonium archive")
        require(providers.isNotEmpty() && providers.size <= 32)
        var count = 0
        val verified = mutableListOf<Pair<String, Boolean>>()
        for (element in providers) {
            val provider = element as? JsonObject ?: error("Invalid Symfonium provider")
            require(provider.integer("providerId") != null && !provider.string("providerUuid").isNullOrBlank() &&
                listOf("songs", "albums", "artists", "genres").all { provider[it] is JsonArray })
            val songs = provider.getValue("songs") as JsonArray
            require(songs.size <= MAX_RATINGS - count)
            count += songs.size
            // Unverifiable rows could conceal another candidate or member. Do not
            // draw a release proof from the remainder of such a provider.
            val paths = songs.map { raw ->
                val song = raw as? JsonObject ?: error("Invalid Symfonium song")
                val rated = symfoniumScore(song) != null
                symfoniumPath(song)?.let { it to rated }
            }
            if (paths.none { it == null }) verified += paths.filterNotNull()
        }
        return SymfoniumCatalogRatingEvidence.playlistHints(verified)
    }

    private fun decodeSymfonium(providers: JsonArray): ParsedRatings {
        require(providers.isNotEmpty()) { "Empty Symfonium backup" }
        val ratings = mutableListOf<PortableRating>()
        var unsupported = 0
        val verifiedSongPaths = mutableSetOf<String>()
        val verifiedRatedPaths = mutableSetOf<String>()
        val reasons = mutableMapOf<String, Int>()
        fun reject(reason: String) { unsupported++; reasons[reason] = (reasons[reason] ?: 0) + 1 }
        for (element in providers) {
            val provider = element as? JsonObject ?: error("Invalid Symfonium provider")
            require(provider.integer("providerId") != null && !provider.string("providerUuid").isNullOrBlank())
            val songs = provider["songs"] as? JsonArray ?: error("Missing Symfonium songs")
            val albums = (provider["albums"] as? JsonArray ?: error("Missing Symfonium albums"))
                .map { it as? JsonObject ?: error("Invalid Symfonium album") }
            val artists = provider["artists"] as? JsonArray ?: error("Missing Symfonium artists")
            val genres = provider["genres"] as? JsonArray ?: error("Missing Symfonium genres")
            val allSongs = songs.map { it as? JsonObject ?: error("Invalid Symfonium song") }
            // Symfonium's file names are relative to primary storage. Accept them
            // only when the provider's SAF document ID independently agrees.
            val paths = allSongs.mapNotNull(::symfoniumPath)
            if (paths.size == allSongs.size) verifiedSongPaths += paths
            require(verifiedSongPaths.size <= MAX_RATINGS) { "Too many verified song paths" }
            val byFolder = paths.groupBy { it.substringBeforeLast('/') }
            for (song in allSongs) {
                val value = symfoniumScore(song) ?: continue
                val path = symfoniumPath(song)
                if (path == null) reject("song_path_unverifiable")
                else if (!validScore(value)) reject("song_rating_invalid")
                else {
                    ratings += PortableRating("RECORDING", value, paths = listOf(path))
                    if (paths.size == allSongs.size) verifiedRatedPaths += path
                }
            }
            val albumTitleCounts = albums.mapNotNull {
                it.string("externalId")?.substringBefore('/')?.let(::titleKey)
            }.groupingBy { it }.eachCount()
            for (album in albums) {
                val value = symfoniumScore(album) ?: continue
                val title = album.string("externalId")?.substringBefore('/')?.takeIf { it.isNotBlank() }
                // No title-only album match: require one uniquely identified
                // directory in this export and later actual local-tag membership.
                val folders = if (title == null) emptyList() else byFolder.keys.filter {
                    folderKey(it.substringAfterLast('/')) == folderKey(title)
                }
                if (title == null || folders.size != 1 || albumTitleCounts[titleKey(title)] != 1 ||
                    !validScore(value)) reject("album_identity_ambiguous")
                else ratings += PortableRating("ALBUM", value,
                    paths = byFolder.getValue(folders.single()).distinct(), albumTitle = title)
            }
            // No artist or genre ID can be inferred from a display name/hash.
            for (entry in artists + genres) {
                if (symfoniumScore(entry as? JsonObject ?: error("Invalid entity")) != null)
                    reject("artist_or_genre_identity_unsupported")
            }
            require(ratings.size + unsupported <= MAX_RATINGS) { "Too many ratings" }
        }
        return ParsedRatings(ratings, unsupported, reasons, symfonium = true,
            preparedCatalogReleases = SymfoniumCatalogRatingEvidence.prepareReleases(verifiedSongPaths),
            onlineReleaseHints = if (verifiedSongPaths.size in 1..1_500)
                SymfoniumCatalogRatingEvidence.playlistHints(verifiedSongPaths.map { it to (it in verifiedRatedPaths) })
            else emptyList())
    }

    private fun symfoniumScore(entry: JsonObject): Double? {
        val raw = entry.integer("userRating") ?: error("Missing or invalid Symfonium userRating")
        require(raw in 0..10) { "Invalid Symfonium rating" }
        return raw.takeUnless { it == 0 }?.div(2.0)
    }

    private fun symfoniumPath(song: JsonObject): String? {
        val path = song.string("file")?.let(::normalizePath) ?: return null
        val uri = song.string("externalId") ?: return null
        val prefix = "content://com.android.externalstorage.documents/tree/"
        if (!uri.startsWith(prefix) || !uri.contains("/document/")) return null
        val documentId = runCatching {
            java.net.URLDecoder.decode(uri.substringAfterLast("/document/").replace("+", "%2B"), "UTF-8")
        }.getOrNull() ?: return null
        if (!documentId.startsWith("primary:")) return null
        return path.takeIf { normalizePath(documentId.removePrefix("primary:")) == it }
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.integer(key: String): Int? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()

    internal fun validScore(value: Double): Boolean =
        value.isFinite() && value in 1.0..5.0 && value * 2 == (value * 2).toInt().toDouble()

    internal fun normalizePath(path: String): String? {
        if (path.isBlank() || path.contains("://") || path.contains('\\') || path.any { it.code < 32 }) return null
        val primary = listOf("/storage/emulated/0/", "/sdcard/", "/storage/self/primary/", "/mnt/sdcard/")
            .firstOrNull { path.startsWith(it) }
        val relative = primary?.let(path::removePrefix) ?: path
        if (relative.split('/').drop(if (relative.startsWith('/')) 1 else 0)
                .any { it.isEmpty() || it == "." || it == ".." }) return null
        return relative
    }

    private fun titleKey(title: String): String =
        Normalizer.normalize(title, Normalizer.Form.NFC).lowercase(Locale.ROOT).trim()

    private fun folderKey(title: String): String = titleKey(title.replace(':', '_'))

    /** One local path may be backed by multiple canonical rows. Never select the first. */
    internal class LocalIndex(rows: List<RatingBackupLocalRow>) {
        private val byPath = rows.mapNotNull { row ->
            normalizePath(row.path)?.let { it to row }
        }.groupBy({ it.first }, { it.second })
        private val byRecording = rows.groupBy { it.recordingId }
        private val byRelease = rows.filter { it.releaseId != null }.groupBy { it.releaseId }

        fun pathsFor(type: String, id: String): List<String> =
            (if (type == "RECORDING") byRecording[id] else if (type == "ALBUM") byRelease[id] else null)
                .orEmpty().mapNotNull { normalizePath(it.path) }.distinct().sorted()

        fun albumTitle(id: String): String? =
            byRelease[id].orEmpty().mapNotNull { it.releaseTitle }.distinct().singleOrNull()

        fun resolve(rating: PortableRating): RatingTarget? = resolveWithReason(rating).first

        fun resolveWithReason(rating: PortableRating): Pair<RatingTarget?, String> {
            if (rating.paths.isEmpty()) return rating.id?.let { RatingTarget(rating.type, it) }
                ?.let { it to "native_identity" } ?: (null to "missing_native_identity")
            val normalized = rating.paths.mapNotNull(::normalizePath).distinct()
            if (normalized.isEmpty()) return null to "path_unverifiable"
            val candidates = normalized.mapNotNull { byPath[it] }
            if (candidates.isEmpty()) return null to "no_local_path_match"
            val ids = candidates.map { rows ->
                when (rating.type) {
                    "RECORDING" -> rows.map { it.recordingId }.toSet()
                    "ALBUM" -> rows.filter { row ->
                        row.releaseTitle != null && rating.albumTitle != null &&
                            titleKey(row.releaseTitle) == titleKey(rating.albumTitle)
                    }.mapNotNull { it.releaseId }.toSet()
                    else -> emptySet()
                }
            }
            if (ids.any { it.size != 1 }) return null to if (rating.type == "ALBUM")
                "release_membership_mismatch_or_ambiguous" else "recording_identity_ambiguous"
            val target = ids.flatten().distinct().singleOrNull()?.let { RatingTarget(rating.type, it) }
            return target?.let { it to "resolved" } ?: (null to "identity_unresolved")
        }
    }
}
