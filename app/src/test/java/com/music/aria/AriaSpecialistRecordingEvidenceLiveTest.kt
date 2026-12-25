package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** Bounded editorial metadata; an artist's releases are not automatically in its genre. */
class AriaSpecialistRecordingEvidenceLiveTest {
    private fun key(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun JsonObject.str(field: String) = (this[field] as? JsonPrimitive)?.contentOrNull.orEmpty()

    @Test fun collectBoundedSpecialistTrackMetadata() = runBlocking {
        assumeTrue(System.getenv("ARIA_SPECIALIST_RECORDINGS") == "1")
        val root = Json.parseToJsonElement(File(requireNotNull(System.getenv("ARIA_SPECIALIST_RECORDING_INPUT")))
            .readText()).jsonObject
        val output = File(requireNotNull(System.getenv("ARIA_SPECIALIST_RECORDING_OUTPUT")))
        val seeds = root["artist_seeds"]?.jsonArray.orEmpty().map { it.jsonObject }
        val jazz = root["jazz_seeds"]?.jsonArray.orEmpty().map { it.jsonObject }
        require(seeds.size <= 6 && jazz.size <= 2)
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider, caps, ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(provider, true, 0)) },
        ))
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission = RateLimitedProviderTransport { gate })), gate)
        val artistRows = mutableListOf<JsonObject>()
        val allReleaseIds = mutableSetOf<String>()
        val allTopIds = mutableSetOf<String>()
        for (seed in seeds) {
            val id = seed.str("apple_id")
            require(id.matches(Regex("[1-9][0-9]{0,19}")))
            val outcome = (gateway.artist(id, "br", editorialOnly = true) as? ProviderCallResult.Success)
                ?.value?.outcome
            val artist = when (outcome) {
                is AppleMusicWebOutcome.Complete -> outcome.value
                is AppleMusicWebOutcome.Partial -> outcome.value
                else -> null
            }
            val valid = artist != null && artist.identity.id == id && artist.identity.storefront == "br" &&
                key(artist.identity.title) == key(seed.str("name"))
            val accepted = artist?.takeIf { valid }
            val top = accepted?.topSongs.orEmpty().filter { it.kind == AppleMusicWebKind.SONG && it.storefront == "br" }.distinctBy { it.id }
            allTopIds += top.map { it.id }
            allReleaseIds += (accepted?.albums.orEmpty() + accepted?.singlesAndEps.orEmpty() + accepted?.featuredAlbums.orEmpty()).map { it.id }
            val sample = mutableListOf<JsonObject>()
            for (item in top.take(3)) {
                // Never call songPreview or a media endpoint: metadata only.
                val detail = if (item.isrc.isNullOrBlank()) {
                    delay(1500)
                    val obtained = (gateway.songCollections(item.id, "br") as? ProviderCallResult.Success)?.value?.outcome
                    when (obtained) {
                        is AppleMusicWebOutcome.Complete -> obtained.value.song
                        is AppleMusicWebOutcome.Partial -> obtained.value.song
                        else -> null
                    }
                } else item
                val verified = detail?.takeIf { it.id == item.id && it.storefront == "br" &&
                    it.kind == AppleMusicWebKind.SONG && key(it.title) == key(item.title) }
                sample += buildJsonObject {
                    put("id", item.id)
                    put("title", item.title)
                    put("isrc", verified?.isrc.orEmpty())
                    verified?.durationMillis?.let { put("duration_ms", it) }
                    put("status", if (verified == null) "metadata_incomplete" else "metadata")
                }
            }
            artistRows += buildJsonObject {
                put("mbid", seed.str("mbid"))
                put("sources", seed["sources"] ?: JsonArray(emptyList()))
                put("status", when {
                    artist == null -> "unavailable_or_infra"
                    !valid -> "artist_identity_conflict"
                    outcome is AppleMusicWebOutcome.Partial -> "partial"
                    else -> "complete"
                })
                put("top_sample", JsonArray(sample))
                put("albums", accepted?.albums.orEmpty().map { it.id }.distinct().size)
                put("singles_eps", accepted?.singlesAndEps.orEmpty().map { it.id }.distinct().size)
                put("top_songs", accepted?.topSongs.orEmpty().map { it.id }.distinct().size)
                put("distinct_release_ids", (accepted?.albums.orEmpty() + accepted?.singlesAndEps.orEmpty() +
                    accepted?.featuredAlbums.orEmpty()).distinctBy { it.id }.size)
            }
            delay(1500)
        }
        val jazzRows = mutableListOf<JsonObject>()
        if (jazz.isNotEmpty()) {
            val result = (gateway.linkedAlbumMetadata(jazz.map { it.str("apple_id") }, "br") as? ProviderCallResult.Success)
                ?.value?.outcome
            val rows = (result as? AppleMusicWebOutcome.Complete)?.value.orEmpty()
            for (seed in jazz) {
                val hits = rows.filter { it.id == seed.str("apple_id") && it.storefront == "br" &&
                    it.kind == AppleMusicWebKind.ALBUM }.distinct()
                val album = hits.singleOrNull()
                jazzRows += buildJsonObject {
                    put("release_group_mbid", seed.str("release_group_mbid"))
                    put("status", when {
                        result !is AppleMusicWebOutcome.Complete -> "infra_or_partial"
                        hits.isEmpty() -> "br_id_absent"
                        album == null -> "ambiguous"
                        key(album.title) != key(seed.str("title")) ||
                            key(album.artistName.orEmpty()) != key(seed.str("artist")) -> "metadata_conflict"
                        else -> "br_group_link_and_metadata"
                    })
                }
            }
        }
        val report = buildJsonObject {
            put("artists", JsonArray(artistRows))
            put("global_distinct_release_ids", allReleaseIds.size)
            put("global_distinct_top_song_ids", allTopIds.size)
            put("jazz_groups", JsonArray(jazzRows))
        }
        output.writeText(report.toString())
        assertTrue("sample accounting mismatch", artistRows.size == seeds.size && jazzRows.size == jazz.size)
    }
}
