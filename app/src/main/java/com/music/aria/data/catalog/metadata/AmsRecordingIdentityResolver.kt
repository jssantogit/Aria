package com.music.aria.data.catalog.metadata

import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.text.Normalizer
import java.util.Locale

/** Exact recording identity, not a search result, genre claim or playback grant. */
internal data class AmsRecordingIdentityClaim(
    val isrc: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
)

internal fun normalizedRecordingIsrc(raw: String): String? =
    raw.trim().uppercase(Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) }

private fun recordingIdentityText(raw: String): String =
    Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

/** A complete, unique ISRC response is mandatory. No first-wins selection
 * across shared ISRCs, no title-only fallback and no duration guesses. */
internal fun verifiedAmsRecordingMbid(
    claim: AmsRecordingIdentityClaim,
    raw: String,
): String? {
    val isrc = normalizedRecordingIsrc(claim.isrc) ?: return null
    if (claim.title.isBlank() || claim.artist.isBlank() || claim.durationMs <= 0) return null
    return runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        val count = root["count"]?.jsonPrimitive?.intOrNull
        val offset = root["offset"]?.jsonPrimitive?.intOrNull
        val rows = root["recordings"]?.jsonArray ?: return null
        if (count != 1 || offset != 0 || rows.size != 1) return null
        val row = rows.single().jsonObject
        val id = row["id"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) }
            ?: return null
        if (row["video"]?.jsonPrimitive?.booleanOrNull != false ||
            row["isrcs"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.mapNotNull(::normalizedRecordingIsrc)?.contains(isrc) != true ||
            recordingIdentityText(row["title"]?.jsonPrimitive?.contentOrNull.orEmpty()) !=
                recordingIdentityText(claim.title)) return null
        val credits = row["artist-credit"]?.jsonArray ?: return null
        if (credits.isEmpty()) return null
        val artist = buildString {
            for (entry in credits) {
                val credit = entry.jsonObject
                val name = credit["name"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: return null
                val mbArtist = credit["artist"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                if (mbArtist?.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) != true)
                    return null
                append(name)
                append(credit["joinphrase"]?.jsonPrimitive?.contentOrNull.orEmpty())
            }
        }
        val length = row["length"]?.jsonPrimitive?.longOrNull ?: return null
        if (length <= 0 || kotlin.math.abs(length.toDouble() - claim.durationMs) > 2000 ||
            recordingIdentityText(artist) != recordingIdentityText(claim.artist)) return null
        id
    }.getOrNull()
}

internal class AmsRecordingIdentityResolver(
    private val client: MusicBrainzClient = MusicBrainzClient(),
) {
    suspend fun resolve(claim: AmsRecordingIdentityClaim): String? {
        val code = normalizedRecordingIsrc(claim.isrc) ?: return null
        val raw = try {
            client.get("recording", mapOf("fmt" to "json", "query" to "isrc:$code",
                "dismax" to "false", "limit" to "2", "offset" to "0"),
                capability = ProviderCapability.IDENTITY)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { return null }
        return verifiedAmsRecordingMbid(claim, raw)
    }
}
