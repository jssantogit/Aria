package com.music.aria.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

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
)

internal data class AriaIndexV2PromotionRecord(
    val enabled: Boolean,
    val promoted: List<AriaIndexV2PromotionEntry>,
)

private val strongIdentity = setOf("AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH")

internal fun currentAriaIndexV2Promotion(): AriaIndexV2PromotionRecord =
    parseAriaIndexV2Promotion(ARIA_INDEX_V2_PROMOTION_JSON)

internal fun parseAriaIndexV2Promotion(json: String): AriaIndexV2PromotionRecord {
    val root = Json.parseToJsonElement(json).jsonObject
    require(root.string("schema") == "aria-index-v2-promotion-v1")
    val enabled = (root["enabled"] as? JsonPrimitive)?.booleanOrNull == true
    val promoted = (root["promoted"] as? JsonArray).orEmpty().map { element ->
        val row = element.jsonObject
        AriaIndexV2PromotionEntry(
            route = row.string("route").orEmpty(),
            tier = row.string("tier").orEmpty(),
            mbid = row.string("mbid").orEmpty(),
            identityStatus = row.string("identity_status").orEmpty(),
            semanticVerdict = row.string("semantic_verdict").orEmpty(),
        )
    }
    if (enabled) {
        require(promoted.size == 11)
        require(promoted.all {
            it.route == "v-pop" && it.tier == "A" &&
                it.identityStatus in strongIdentity && it.semanticVerdict == "YES" &&
                it.mbid.isNotBlank()
        })
        require(promoted.map { it.mbid }.toSet().size == 11)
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

/** V-pop Index V2 rows must be on the promotion allowlist. Other routes stay
 * on their current path and are not newly promoted by this record. */
internal fun ariaIndexV2AdmitRows(
    route: String,
    rows: List<com.music.aria.ui.screens.CanonicalCatalogSearchRow>,
    record: AriaIndexV2PromotionRecord,
): List<com.music.aria.ui.screens.CanonicalCatalogSearchRow> {
    if (route != "v-pop") return rows
    if (!record.enabled) return emptyList()
    val allowed = record.promoted.filter { it.route == "v-pop" && it.tier == "A" }.map { it.mbid }.toSet()
    return rows.filter { it.musicBrainzId in allowed }
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
