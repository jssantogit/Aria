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

/** Metadata only: exact artist IDs and names. Never requests audio or image bytes. */
class AriaSpecialistAmsMetadataLiveTest {
    private fun key(value: String) = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun JsonObject.str(field: String) = (this[field] as? JsonPrimitive)?.contentOrNull.orEmpty()

    @Test fun verifySpecialistArtistMetadataInBrazil() = runBlocking {
        assumeTrue(System.getenv("ARIA_SPECIALIST_AMS") == "1")
        val input = File(requireNotNull(System.getenv("ARIA_SPECIALIST_INPUT")))
        val output = File(requireNotNull(System.getenv("ARIA_SPECIALIST_OUTPUT")))
        val root = Json.parseToJsonElement(input.readText()).jsonObject
        val seeds = root["candidates"]?.jsonArray.orEmpty().map { it.jsonObject }
        require(seeds.size <= 36 && seeds.map { it.str("apple_id") }.distinct().size == seeds.size)
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps = setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.CATALOG_SEARCH)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            listOf(ProviderDescriptor(provider, caps, ProviderReadiness.READY)),
            caps.associateWith { listOf(ProviderChoice(provider, true, 0)) },
        ))
        val gateway = AppleMusicWebEditorialGateway(AppleMusicWebCatalog(AppleMusicWebPolicyTransport(
            admission = RateLimitedProviderTransport { gate })), gate)
        val evidence = mutableListOf<JsonObject>()
        for (batch in seeds.chunked(12)) {
            val ids = batch.map { it.str("apple_id") }
            require(ids.all { it.matches(Regex("[1-9][0-9]{0,19}")) })
            val result = gateway.linkedArtistMetadata(ids, "br")
            val complete = (result as? ProviderCallResult.Success)?.value?.outcome as? AppleMusicWebOutcome.Complete
            val rows = complete?.value.orEmpty()
            for (seed in batch) {
                val matches = rows.filter { it.id == seed.str("apple_id") &&
                    it.storefront == "br" && it.kind == AppleMusicWebKind.ARTIST }.distinct()
                val artist = matches.singleOrNull()
                val status = when {
                    complete == null -> "ams_infra_or_partial"
                    matches.isEmpty() -> "br_id_absent"
                    artist == null -> "ambiguous_ams_metadata"
                    key(artist.title) != key(seed.str("name")) -> "artist_name_conflict"
                    else -> "br_exact_id_and_name"
                }
                evidence += buildJsonObject {
                    put("mbid", seed.str("mbid"))
                    put("sources", seed["sources"] ?: JsonArray(emptyList()))
                    put("proof", seed.str("proof"))
                    put("status", status)
                    put("artwork_declared", artist?.artworkUrl?.isNotBlank() == true)
                }
            }
            delay(1500)
        }
        val counts = evidence.groupingBy { it.str("status") }.eachCount()
        println("SPECIALIST_AMS_TOTAL " + seeds.size + " " + counts)
        val bySource = evidence.flatMap { item ->
            item["sources"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content to item.str("status") }
        }.groupBy({ it.first }) { it.second }.mapValues { (_, statuses) -> statuses.groupingBy { it }.eachCount() }
        println("SPECIALIST_AMS_BY_SOURCE " + bySource)
        output.writeText(buildJsonObject {
            put("count", seeds.size)
            put("rows", JsonArray(evidence))
            put("summary", buildJsonObject { counts.forEach { (k, v) -> put(k, v) } })
        }.toString())
        assertTrue("sample accounting mismatch", evidence.size == seeds.size)
    }
}
