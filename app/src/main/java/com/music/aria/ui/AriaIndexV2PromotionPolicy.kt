package com.music.aria.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.data.catalog.metadata.normalizedRecordingIsrc

/**
 * Index V2 admission reads the promotion record. The 2026-12-24 decision
 * promotes only the eleven V-pop tier A recordings with strong identity proof
 * and semantic YES. Disabling the record reverses the promotion.
 */
internal data class AriaIndexV2PromotionEntry(
    val route: String,
    val tier: String,
    val mbid: String,
    val identityStatus: String,
    val semanticVerdict: String,
    val proof: String,
    val amsId: String,
    val amsIsrc: String,
    val recordingGenres: Set<String>,
)

internal data class AriaIndexV2PromotionRecord(
    val enabled: Boolean,
    val promoted: List<AriaIndexV2PromotionEntry>,
)

private val strongIdentity = setOf("AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH")

private val bundledPromotion by lazy {
    runCatching { parseAriaIndexV2Promotion(ARIA_INDEX_V2_PROMOTION_JSON) }
        .getOrElse { AriaIndexV2PromotionRecord(false, emptyList()) }
}

internal fun currentAriaIndexV2Promotion(): AriaIndexV2PromotionRecord = bundledPromotion

internal fun parseAriaIndexV2Promotion(json: String): AriaIndexV2PromotionRecord {
    val root = Json.parseToJsonElement(json).jsonObject
    require(root.string("schema") == "aria-index-v2-promotion-v1")
    val enabled = (root["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        ?: error("Invalid promotion switch")
    val promoted = (root["promoted"] as? JsonArray).orEmpty().map { element ->
        val row = element.jsonObject
        AriaIndexV2PromotionEntry(
            route = row.string("route").orEmpty(),
            tier = row.string("tier").orEmpty(),
            mbid = row.string("mbid").orEmpty(),
            identityStatus = row.string("identity_status").orEmpty(),
            semanticVerdict = row.string("semantic_verdict").orEmpty(),
            proof = row.string("proof").orEmpty(),
            amsId = row.string("ams_id").orEmpty(),
            amsIsrc = row.string("ams_isrc").orEmpty(),
            recordingGenres = (row["recording_genres"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull }.toSet(),
        )
    }
    if (enabled) {
        require(root.string("source_run") == "51521921283" && root.string("snapshot") == "20261216-002810")
        require(promoted.size == 11)
        require(promoted.all {
            it.route == "v-pop" && it.tier == "A" &&
                it.identityStatus in strongIdentity && it.semanticVerdict == "YES" &&
                canonicalPromotionMbid(it.mbid) != null && it.amsId.matches(Regex("[0-9]{1,20}")) &&
                "v-pop" in it.recordingGenres && when (it.identityStatus) {
                    "AMS_ISRC_MATCH" -> it.proof == "isrc" && normalizedRecordingIsrc(it.amsIsrc) != null
                    "AMS_EXPLICIT_LINK_MATCH" -> it.proof == "apple_link"
                    else -> false
                }
        })
        require(promoted.map { it.mbid }.toSet().size == 11)
        require(promoted.map { it.amsId }.toSet().size == 11)
    }
    return AriaIndexV2PromotionRecord(enabled, promoted)
}

internal fun ariaIndexV2Promoted(
    route: String,
    tier: String,
    mbid: String,
    record: AriaIndexV2PromotionRecord,
): Boolean = record.enabled && record.promoted.any {
    it.route == route && it.tier == tier && it.mbid == mbid
}

/** Supplement only this exact authorized slice. The signed shard and live proof
 * still decide membership, freshness, and actions. A study record is not a
 * replacement for the existing community catalog or an AMS playback grant. */
internal fun ariaIndexV2SupplementalMbids(
    route: String,
    exactTag: String,
    record: AriaIndexV2PromotionRecord = currentAriaIndexV2Promotion(),
): Set<UUID> = if (record.enabled && route == "v-pop" && exactTag == "v-pop") {
    record.promoted.filter { it.route == route && it.tier == "A" }
        .mapNotNull { canonicalPromotionMbid(it.mbid) }.toSet()
} else emptySet()

internal fun ariaIndexV2SupplementRows(
    route: String,
    rows: List<CanonicalCatalogSearchRow>,
    record: AriaIndexV2PromotionRecord,
): List<CanonicalCatalogSearchRow> {
    val allowed = ariaIndexV2SupplementalMbids(route, route, record).map(UUID::toString).toSet()
    return rows.filter {
        it.kind == CanonicalSearchKind.RECORDING && it.musicBrainzId in allowed
    }.distinctBy { it.musicBrainzId }
}

private fun canonicalPromotionMbid(value: String): UUID? = runCatching {
    UUID.fromString(value).takeIf { it != UUID(0, 0) && it.toString() == value }
}.getOrNull()

private fun JsonObject.string(key: String) =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
