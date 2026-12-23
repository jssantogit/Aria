package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderRequestDeniedException
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Experimental exact lookup. The shared MusicBrainzClient enforces the
 * CATALOG_SEARCH ticket and rate limit on every request and retry.
 * No production consumer or playback grant.
 */
internal class MusicBrainzShardLookupAdapter(
    private val client: MusicBrainzClient = MusicBrainzClient(),
    /** Injectable clock keeps proof freshness deterministic in adapter contracts. */
    private val clock: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val json = Json { isLenient = false }
    private val mbidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val nil = UUID(0L, 0L)

    suspend fun lookup(
        recording: UUID,
        exactTag: String,
        isAuthorized: () -> Boolean,
    ): MusicBrainzShardLookup {
        if (!isAuthorized()) return MusicBrainzShardLookup.Unavailable
        require(recording != nil && exactTag.isNotBlank() &&
            exactTag == exactTag.trim().lowercase(Locale.ROOT))
        // Start the proof clock before the shared rate limiter and network request.
        // Release membership may require more requests; it must not refresh this Recording evidence.
        val recordingObservedAt = clock()
        val root = request(
            "recording/$recording",
            "artist-credits+tags+releases+release-groups+isrcs",
            isAuthorized,
        ) ?: return MusicBrainzShardLookup.Unavailable
        if (!isAuthorized()) return MusicBrainzShardLookup.Unavailable
        val responseRecording = root.mbid("id") ?: return MusicBrainzShardLookup.Unavailable
        val artistCredit = root.array("artist-credit")?.takeIf { it.isNotEmpty() }
        val credits = artistCredit?.map { item ->
            (item as? JsonObject)?.obj("artist")?.mbid("id")
        }?.let { ids -> if (ids.any { it == null }) null else ids.filterNotNull() }
        val artistDisplayParts = artistCredit?.map { item ->
            val credit = item as? JsonObject
            val name = credit?.string("name")?.takeIf { it.isNotBlank() }
                ?: credit?.obj("artist")?.string("name")?.takeIf { it.isNotBlank() }
            if (name.isNullOrBlank()) null else name + credit?.string("joinphrase").orEmpty()
        }
        val artistDisplay = artistDisplayParts
            ?.takeIf { parts -> parts.all { !it.isNullOrBlank() } }
            ?.joinToString("") { it.orEmpty() }?.trim()
            ?.takeIf { it.isNotBlank() && it.length <= 512 && it.none { ch -> ch.isISOControl() } }
        val title = root.string("title")?.trim()?.takeIf { it.isNotBlank() && it.length <= 240 && it.none(Char::isISOControl) }
        val tag = exactRecordingTagEvidence(root["tags"], exactTag)
        val video = root.flag("video")
        val recordingDurationMs = (root["length"] as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }
        val recordingIsrc = root.array("isrcs").orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.content?.let(::normalizedRecordingIsrc)
        }.distinct().singleOrNull()
        fun observed(
            release: UUID?,
            releaseGroup: UUID? = null,
            releaseGroupPrimaryType: String? = null,
        ) = MusicBrainzShardLookup.Observed(
            MusicBrainzShardCurrentProof(
                responseRecording, title, artistDisplay, credits, tag, video, release,
                recordingObservedAt, releaseGroup, releaseGroupPrimaryType,
                recordingDurationMs, recordingIsrc,
            ),
        )
        // Preserve a valid but mismatched response MBID as observed identity evidence.
        // The resolver will reject it explicitly instead of misreporting it as unavailable.
        if (responseRecording != recording) return observed(null)
        if (credits == null || title == null || !canonicalStreamingTitleIsSafe(title) ||
            artistDisplay == null || tag == null || video != false)
            return observed(null)

        // The recording lookup's release list is only a bounded set of
        // hints. Confirm status/type and an actual non-data track by exact
        // release lookup. Never infer track membership from title or group.
        val releases = root.array("releases") ?: return MusicBrainzShardLookup.Unavailable
        var incomplete = false
        val ids = releases.mapNotNull { item ->
            val release = item as? JsonObject ?: run {
                incomplete = true
                return@mapNotNull null
            }
            val status = release.string("status")
            if (status.isNullOrBlank()) {
                incomplete = true
                return@mapNotNull null
            }
            if (status != "Official") return@mapNotNull null
            val releaseId = release.mbid("id")
            if (releaseId == null) {
                incomplete = true
                return@mapNotNull null
            }
            val groupValue = release["release-group"]
            if (groupValue != null) {
                val group = groupValue as? JsonObject
                if (group == null || group.mbid("id") == null ||
                    group.string("primary-type").isNullOrBlank()
                ) {
                    incomplete = true
                    return@mapNotNull releaseId
                }
                if (!group.eligibleGroup()) return@mapNotNull null
            }
            releaseId
        }.distinct().sortedBy(UUID::toString)
        if (ids.isEmpty()) return if (incomplete) MusicBrainzShardLookup.Unavailable else observed(null)
        if (ids.size > MAX_RELEASE_LOOKUPS) incomplete = true
        for (releaseId in ids.take(MAX_RELEASE_LOOKUPS)) {
            if (!isAuthorized()) return MusicBrainzShardLookup.Unavailable
            val release = request("release/$releaseId", "recordings+release-groups+media", isAuthorized)
            if (!isAuthorized()) return MusicBrainzShardLookup.Unavailable
            if (release == null || release.mbid("id") != releaseId) {
                incomplete = true
                continue
            }
            val status = release.string("status")
            if (status.isNullOrBlank()) {
                incomplete = true
                continue
            }
            if (status != "Official") continue
            val group = release.obj("release-group")
            if (group == null || group.mbid("id") == null ||
                group.string("primary-type").isNullOrBlank()
            ) {
                incomplete = true
                continue
            }
            if (!group.eligibleGroup()) continue
            val media = release.array("media")
            if (media == null) {
                incomplete = true
                continue
            }
            // WS/2 Medium.pm serializes cdtoc_tracks into "tracks":
            // positive positions, excluding data tracks. "data-tracks" and
            // "pregap" are separate lists/objects. The Track JSON serializer
            // does not emit isDataTrack (upstream Medium.pm blob 3d616ad,
            // Entity/Medium.pm blob 196db75). Require the actual wire contract,
            // never infer audio from the absence of an arbitrary field alone.
            val mediaObjects = media.mapNotNull { it as? JsonObject }
            if (mediaObjects.size != media.size) incomplete = true
            val excludedTrackIds = mediaObjects.flatMap { medium ->
                val dataTrackValue = medium["data-tracks"]
                val dataTracks = medium.array("data-tracks")
                if (dataTrackValue != null && dataTracks == null) incomplete = true
                if (dataTracks.orEmpty().any { item ->
                        val track = item as? JsonObject
                        track == null || track.mbid("id") == null
                    }) incomplete = true
                val pregapValue = medium["pregap"]
                val pregap = medium.obj("pregap")
                if (pregapValue != null && (pregap == null || pregap.mbid("id") == null))
                    incomplete = true
                dataTracks.orEmpty().mapNotNull { (it as? JsonObject)?.mbid("id") } +
                    listOfNotNull(pregap?.mbid("id"))
            }.toSet()
            val tracks = mediaObjects.flatMap { medium ->
                val trackCount = (medium["track-count"] as? JsonPrimitive)
                    ?.takeUnless { it.isString }?.intOrNull
                val trackValue = medium["tracks"]
                val trackList = medium.array("tracks")
                if (trackValue != null && trackList == null) incomplete = true
                if (trackList == null) {
                    if (trackCount != 0) incomplete = true
                    emptyList()
                } else {
                    // Medium.pm exposes only cdtoc_tracks in "tracks" and
                    // publishes their complete expected count separately.
                    // A partial page cannot prove absence; keep searching but
                    // classify the result as unavailable if no exact hit appears.
                    if (trackCount == null || trackCount != trackList.size) incomplete = true
                    val parsed = trackList.mapNotNull { it as? JsonObject }
                    if (parsed.size != trackList.size) incomplete = true
                    if (parsed.any { track ->
                            track.mbid("id") == null ||
                                track.obj("recording")?.mbid("id") == null ||
                                ((track["position"] as? JsonPrimitive)
                                    ?.takeUnless { it.isString }?.intOrNull ?: 0) <= 0
                        }) incomplete = true
                    parsed
                }
            }
            if (tracks.any { it.mbid("id") in excludedTrackIds }) incomplete = true
            if (tracks.any { track ->
                    val trackId = track.mbid("id")
                    val position = (track["position"] as? JsonPrimitive)
                        ?.takeUnless { it.isString }?.intOrNull
                    trackId != null && trackId !in excludedTrackIds &&
                        position != null && position > 0 &&
                        track.obj("recording")?.mbid("id") == recording &&
                        (track["isDataTrack"] == null || track.flag("isDataTrack") == false)
                }) return observed(releaseId, group.mbid("id"), group.string("primary-type"))
        }
        return if (incomplete) MusicBrainzShardLookup.Unavailable else observed(null)
    }

    private suspend fun request(
        path: String,
        includes: String,
        isAuthorized: () -> Boolean,
    ): JsonObject? {
        if (!isAuthorized()) return null
        val raw = try {
            client.getLimited(
                path, mapOf("fmt" to "json", "inc" to includes),
                MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES, ProviderCapability.CATALOG_SEARCH,
            )
        } catch (denied: ProviderRequestDeniedException) {
            throw denied
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ResponseException) {
            return null
        } catch (_: IOException) {
            return null
        }
        if (!isAuthorized()) return null
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.array(key: String) = this[key] as? JsonArray
    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.flag(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    private fun JsonObject.mbid(key: String): UUID? = string(key)
        ?.takeIf(mbidPattern::matches)?.let(UUID::fromString)?.takeUnless { it == nil }
    private fun JsonObject.eligibleGroup(): Boolean =
        mbid("id") != null && string("primary-type") in setOf("Album", "EP", "Single")

    private companion object {
        const val MAX_RELEASE_LOOKUPS = 2
    }
}
