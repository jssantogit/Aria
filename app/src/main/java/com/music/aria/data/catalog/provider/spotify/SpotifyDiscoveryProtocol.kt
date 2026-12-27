package com.music.aria.data.catalog.provider.spotify

import kotlinx.serialization.json.*
import java.net.URI

// Operation definitions adapted from SpotifyScraper 3.9.2. See third_party/SpotifyScraper/LICENSE.
internal enum class Operation(val root: String, val wire: String = "", val hash: String = "") {
    TRACK("trackUnion", "getTrack", "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294"),
    ALBUM("albumUnion", "getAlbum", "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10"),
    ARTIST("artistUnion", "queryArtistOverview", "ae0e2958a4ab645b35ca19ac04d0495ae12d9c5d7b7286217674801a9aab281a"),
    PLAYLIST("playlistV2", "fetchPlaylist", "a65e12194ed5fc443a1cdebed5fabe33ca5b07b987185d63c72483867ad13cb4"),
    EPISODE("episodeUnionV2", "getEpisodeOrChapter", "3416929067571ac4b79db16716be3c6ea5f6265f7975a0ee94b1fc5ee1dc1e9d"),
    SHOW("podcastUnionV2", "queryShowMetadataV2", "aaad798a17a43c0f443c45d630a83df39d2ca1062a090c2e4fb045d6b00ab360"),
    SHOW_EPISODES("podcastUnionV2", "queryPodcastEpisodes", "06046f9b939d56c8eb7cdbb687da938de1164c006871aec91dc26e4dc7d8eb08"),
    ARTIST_RELATED("artistUnion", "queryArtistRelated", "3d031d6cb22a2aa7c8d203d49b49df731f58b1e2799cc38d9876d58771aa66f3"),
    ARTIST_DISCOGRAPHY("artistUnion", "queryArtistDiscographyAll", "5e07d323febb57b4a56a42abbf781490e58764aa45feb6e3dc0591564fc56599"),
    SIMILAR_ALBUMS("seoRecommendedTrackAlbum", "similarAlbumsBasedOnThisTrack", "1d1f93a737498adca2c892c73af87fc0b052afe4e1a33c989540c32413dfae17"),
    ARTIST_CONCERTS("concerts", "ArtistConcerts", "ef53c43b865496b9890b7167eab1dc614a8949ef9451b3c41184ea888de8bd2b"),
    SEARCH("searchV2", "searchDesktop", "eff59fa0a3d026b88b56fddbcf4bdfa16a186b8175a5c1a358c072e053c2e5b0"),
    COLORS("extractedColors", "fetchExtractedColors", "36e90fcaea00d47c695fce31874efeb2519b97d4cd0ee1abfb4f8dc9348596ea"),
    CREDITS("credits"), PROFILE("profile")
}

internal enum class Kind(val wire: String, val op: Operation?) {
    TRACK("track", Operation.TRACK), ALBUM("album", Operation.ALBUM),
    ARTIST("artist", Operation.ARTIST), PLAYLIST("playlist", Operation.PLAYLIST),
    SHOW("show", Operation.SHOW), EPISODE("episode", Operation.EPISODE),
    USER("user", Operation.PROFILE), CONCERT("concert", null)
}

internal data class Key(val kind: Kind, val id: String) {
    init {
        require(if (kind == Kind.USER) id.matches(Regex("[a-zA-Z0-9_.-]{1,128}")) && id !in setOf(".", "..")
            else id.matches(Regex("[a-zA-Z0-9]{22}")))
    }
    val uri get() = "spotify:${kind.wire}:$id"
    val url get() = "https://open.spotify.com/${kind.wire}/$id"
    companion object {
        fun parse(raw: String?): Key? {
            if (raw == null) return null
            val parts = if (raw.startsWith("spotify:")) raw.removePrefix("spotify:").split(':') else {
                val u = runCatching { URI(raw) }.getOrNull() ?: return null
                if (u.scheme != "https" || u.rawAuthority != "open.spotify.com") return null
                u.rawPath.trim('/').replaceFirst(Regex("^intl-[a-z]{2}/"), "").split('/')
            }
            if (parts.size != 2) return null
            val kind = Kind.entries.find { it.wire == parts[0] } ?: return null
            return runCatching { Key(kind, parts[1]) }.getOrNull()
        }
    }
}

internal data class Query(val op: Operation, val value: String, val offset: Int = 0, val limit: Int = 20) {
    val kind = when (op) {
        Operation.ARTIST_RELATED, Operation.ARTIST_DISCOGRAPHY, Operation.ARTIST_CONCERTS -> Kind.ARTIST
        Operation.SIMILAR_ALBUMS, Operation.CREDITS -> Kind.TRACK
        Operation.SHOW_EPISODES -> Kind.SHOW
        else -> Kind.entries.firstOrNull { it.op == op }
    }
    val key = kind?.let { Key(it, value) }
    init {
        require(offset in 0..1_000_000 && limit in 1..50)
        if (op == Operation.SEARCH) require(value.isNotBlank() && value.length <= 200)
        if (op == Operation.COLORS) require(value.matches(Regex("spotify:image:[a-fA-F0-9]{40}")))
        if (offset != 0) require(op in paged)
    }
    fun body() = buildJsonObject {
        require(op.hash.isNotBlank())
        put("operationName", op.wire)
        putJsonObject("extensions") {
            putJsonObject("persistedQuery") {
                put("version", 1)
                put("sha256Hash", op.hash)
            }
        }
        putJsonObject("variables") {
            when (op) {
                Operation.SEARCH -> {
                    put("searchTerm", value)
                    put("numberOfTopResults", 5)
                    put("includeAudiobooks", false)
                    put("includePreReleases", true)
                    put("includeAlbumPreReleases", false)
                    put("includeAuthors", false)
                    put("includeEpisodeContentRatingsV2", false)
                }
                Operation.COLORS -> putJsonArray("imageUris") { add(value) }
                Operation.ARTIST_CONCERTS -> {
                    put("artistUri", requireNotNull(key).uri)
                    put("includeNearby", false)
                }
                else -> put("uri", requireNotNull(key).uri)
            }
            if (op in paged) {
                put("offset", offset)
                put("limit", limit)
            }
            if (op == Operation.ARTIST || op == Operation.ALBUM) put("locale", "")
            if (op == Operation.ARTIST) put("includePrerelease", false)
            if (op == Operation.PLAYLIST) put("enableWatchFeedEntrypoint", false)
            if (op == Operation.SIMILAR_ALBUMS) put("limit", limit.coerceAtMost(10))
        }
    }
    companion object {
        val paged = setOf(Operation.ALBUM, Operation.PLAYLIST, Operation.ARTIST_DISCOGRAPHY,
            Operation.SHOW_EPISODES, Operation.SEARCH)
        fun forKey(key: Key) = Query(requireNotNull(key.kind.op), key.id)
    }
}

internal val chartPlaylists = linkedMapOf(
    "Top 50 - Global" to Key(Kind.PLAYLIST, "37i9dQZEVXbMDoHDwVN2tF"),
    "Top 50 - USA" to Key(Kind.PLAYLIST, "37i9dQZEVXbLRQDuF5jeBp"),
    "Top Songs - Global" to Key(Kind.PLAYLIST, "37i9dQZEVXbNG2KDcFcKOF"),
    "Today's Top Hits" to Key(Kind.PLAYLIST, "37i9dQZF1DXcBWIGoYBM5M"),
)
