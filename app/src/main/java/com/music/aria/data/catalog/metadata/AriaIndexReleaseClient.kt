package com.music.aria.data.catalog.metadata

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** Private GitHub Releases transport. Authorization headers never follow redirects. */
internal class AriaIndexReleaseClient(
    private val token: String,
    private val isAuthorized: () -> Boolean,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val nanoClock: () -> Long = System::nanoTime,
) {
    private val started = nanoClock()
    private fun active(): Boolean = isAuthorized() &&
        nanoClock() - started in 0L..45_000_000_000L

    internal class Release(
        val generation: Long,
        val entryCount: Int,
        val source: MusicBrainzIndexPackageSource,
    )

    fun latest(): Release? {
        if (!active() || !isValidAriaIndexReaderToken(token)) return null
        return try {
            val bytes = get(URI.create("$API/releases/latest"), "application/vnd.github+json", 4_000_000)
                ?: return null
            val json = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            if (json.flag("draft") != false || json.flag("prerelease") != false) return null
            val tag = json.string("tag_name") ?: return null
            val generation = tagPattern.matchEntire(tag)
                ?.groupValues?.get(1)?.toLongOrNull() ?: return null
            val array = json["assets"]?.jsonArray ?: return null
            if (array.size == 1) {
                val row = array[0].jsonObject
                val name = row.string("name") ?: return null
                val count = MusicBrainzPackedIndex.count(name) ?: return null
                val id = row.number("id") ?: return null
                val size = row.number("size") ?: return null
                if (row.string("state") != "uploaded" || id <= 0 ||
                    size !in 20L..MusicBrainzPackedIndex.MAX_BYTES.toLong() || !active()) return null
                val packed by lazy {
                    get(URI.create("$API/releases/assets/$id"), "application/octet-stream", size.toInt())
                        ?.takeIf { it.size == size.toInt() }
                        ?.let { MusicBrainzPackedIndex.parse(it, count) }
                }
                return Release(generation, count, MusicBrainzIndexPackageSource { part ->
                    if (!active()) null else packed?.open(part)?.takeIf { active() }
                })
            }
            val count = array.size - 2
            if (count !in 1..MusicBrainzCompactManifestVerifier.MAX_ENTRIES) return null
            data class Asset(val id: Long, val size: Int)
            val assets = mutableMapOf<String, Asset>()
            val ids = mutableSetOf<Long>()
            var total = 0L
            for (element in array) {
                val row = element.jsonObject
                val name = row.string("name") ?: return null
                val id = row.number("id") ?: return null
                val size = row.number("size") ?: return null
                val limit = when (name) {
                    "manifest.bin" -> MusicBrainzCompactManifestVerifier.MAX_BYTES
                    "signature.der" -> 80
                    else -> if (shardPattern.matches(name)) MusicBrainzCompactShardReader.MAX_BYTES else return null
                }
                if (row.string("state") != "uploaded" || id <= 0 || !ids.add(id) ||
                    size !in 1L..limit.toLong() || assets.put(name, Asset(id, size.toInt())) != null) return null
                total += size
                if (total > 36_000_080L) return null
            }
            val expected = setOf("manifest.bin", "signature.der") +
                (0 until count).map { "shard-$it.bin" }
            if (assets.keys != expected || !active()) return null
            Release(generation, count, MusicBrainzIndexPackageSource { name ->
                val asset = assets[name]
                if (asset == null || !active()) null
                else get(URI.create("$API/releases/assets/${asset.id}"),
                    "application/octet-stream", asset.size)?.takeIf { it.size == asset.size }
                    ?.let(::ByteArrayInputStream)
            })
        } catch (_: Exception) { null }
    }

    /** Stable private GitHub file, updated atomically by the index publisher. */
    fun staticChannelEnvelope(): ByteArray? {
        if (!active() || !isValidAriaIndexReaderToken(token)) return null
        return get(URI.create("$API/contents/channels/catalog-v2.json"), "application/vnd.github.raw+json", AriaStaticChannel.MAX_ENVELOPE)
    }

    fun staticAsset(pin: AriaPagedAssetPin, cap: Int): ByteArray? {
        if (!active() || !isValidAriaIndexReaderToken(token) || pin.id <= 0 || pin.size !in 1..cap.toLong()) return null
        return get(URI.create("$API/releases/assets/${pin.id}"), "application/octet-stream", pin.size.toInt())
            ?.takeIf { it.size.toLong() == pin.size }
    }

    private fun get(initial: URI, accept: String, cap: Int): ByteArray? {
        var uri = initial
        for (hop in 0..3) {
            if (!active() || !isAllowedAriaIndexUri(uri, hop == 0)) return null
            val connection = try { openConnection(uri.toURL()) } catch (_: IOException) { return null }
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.connectTimeout = 5_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "Aria-Index")
                if (hop == 0) {
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                if (!active()) return null
                when (connection.responseCode) {
                    200 -> {
                        val length = connection.contentLengthLong
                        if (length > cap || length == 0L) return null
                        val out = ByteArrayOutputStream(minOf(cap, 8192))
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(8192)
                            while (active()) {
                                val n = input.read(buffer)
                                if (n < 0) return out.toByteArray().takeIf { active() && it.isNotEmpty() &&
                                    (length < 0 || length == it.size.toLong()) }
                                if (n == 0 || n > cap - out.size()) return null
                                out.write(buffer, 0, n)
                            }
                        }
                        return null
                    }
                    301, 302, 303, 307, 308 -> {
                        // Only binary assets may redirect. Never forward the PAT.
                        if (accept != "application/octet-stream") return null
                        val location = connection.getHeaderField("Location") ?: return null
                        uri = URI.create(location)
                    }
                    else -> return null
                }
            } catch (_: Exception) { return null }
            finally { connection.disconnect() }
        }
        return null
    }

    private companion object {
        const val API = "https://api.github.com/repos/jssantogit/Aria-Index"
        val tagPattern = Regex("musicbrainz-([1-9][0-9]{0,18})")
        val shardPattern = Regex("shard-(0|[1-9][0-9]{0,3})\\.bin")
    }
}

internal fun isAllowedAriaIndexUri(uri: URI, initial: Boolean): Boolean {
    if (uri.scheme != "https" || uri.userInfo != null || uri.fragment != null ||
        (uri.port != -1 && uri.port != 443)) return false
    return if (initial) uri.host == "api.github.com" && uri.rawQuery == null &&
        (uri.path == "/repos/jssantogit/Aria-Index/releases/latest" ||
            uri.path == "/repos/jssantogit/Aria-Index/contents/channels/catalog-v2.json" ||
            Regex("/repos/jssantogit/Aria-Index/releases/assets/[1-9][0-9]*").matches(uri.path))
    else uri.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
}

/** Metadata types must match the GitHub contract; no string/number coercion. */
private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(key: String): Long? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

private fun JsonObject.flag(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
