package com.music.aria.ui

import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/** Runtime-only, opt-in sink. Pure catalog tests do not need Android diagnostics. */
internal object CatalogDecisionTrace {
    internal interface Sink {
        fun enabled(): Boolean
        fun detailEnabled(): Boolean = false
        /** Changes when a new capture starts or existing evidence is cleared. */
        fun captureEpoch(): Long = 0L
        fun record(fields: Map<String, String>)
    }

    @Volatile var sink: Sink? = null
    private val counter = AtomicLong()
    private val activeFlow = ThreadLocal<Flow?>()

    fun currentFields(): Map<String, String> = activeFlow.get()?.correlation().orEmpty()

    fun hasActiveFlow(): Boolean = activeFlow.get() != null && enabled()

    fun currentDecision(stage: String, reason: String) {
        activeFlow.get()?.event(stage, reason)
    }

    fun observeCurrent(stage: String, reason: String, fields: Map<String, String>) {
        activeFlow.get()?.attributes(stage, reason, fields)
    }

    suspend fun <T> within(flow: Flow?, block: suspend () -> T): T =
        if (flow == null) block() else withContext(activeFlow.asContextElement(flow)) { block() }

    fun snapshotRef(shelves: List<HomeShelf>): String = scopeRef(buildString {
        for (shelf in shelves) {
            append(shelf.catalogRole?.moduleId.orEmpty()).append('|')
            for (card in shelf.items) {
                val route = card.browseId.orEmpty()
                if (isPublicRoute(route)) append(route.length).append(':').append(route)
                else append("unknown;")
            }
            append('\n')
        }
    })

    private fun isPublicRoute(route: String): Boolean = route.startsWith("apple_music_web:") ||
        route.startsWith("catalog:") || route.startsWith("itunes:") || route.startsWith("discogs:")
    private val salt by lazy { java.util.UUID.randomUUID().toString() }

    fun enabled(): Boolean = sink?.enabled() == true

    internal data class ObservationEpoch(val sink: Sink?, val epoch: Long, val detailed: Boolean)
    fun observationEpoch(): ObservationEpoch {
        val target = sink?.takeIf { it.enabled() }
        return ObservationEpoch(target, target?.captureEpoch() ?: 0L, target?.detailEnabled() == true)
    }

    /** Scope is a public genre label, never a user query or raw route in output. */
    fun scopeRef(value: String): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256")
            .digest((salt + "|" + value).toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        return buildString(24) {
            for (i in 0 until 12) {
                val b = bytes[i].toInt() and 255
                append(hex[b ushr 4]); append(hex[b and 15])
            }
        }
    }

    /** The selected model may differ from the catalog URL (resolution or fallback).
     * Only explicit public routes and opaque references leave this boundary. */
    fun artwork(route: String?, declared: String?, requested: String?, stage: String, layout: String) {
        if (!enabled() || route == null || !isPublicRoute(route)) return
        val provider = when {
            route.startsWith("apple_music_web:") -> "ams"
            route.startsWith("catalog:") -> "musicbrainz"
            route.startsWith("itunes:") -> "itunes"
            else -> "discogs"
        }
        val fields = linkedMapOf("catalogProvider" to provider, "operation" to "artwork_ui",
            "stage" to "painter", "reason" to stage, "layout" to layout,
            "cardRef" to scopeRef(route))
        declared?.takeIf(String::isNotBlank)?.let { fields["declaredImageRef"] = scopeRef(it) }
        requested?.takeIf(String::isNotBlank)?.let { fields["imageRef"] = scopeRef(it) }
        recordAggregate(fields)
    }

    fun nextImageRequestRef(): String = "image_" + counter.incrementAndGet()

    fun recordAggregate(fields: Map<String, String>) {
        val target = sink ?: return
        if (target.enabled()) target.record(fields)
    }

    // Only known public corpus labels may be written in clear text. Arbitrary
    // native taxonomy IDs, user input and titles remain salted references.
    private val corpusLabels = setOf("indie pop", "alternative rock", "trap", "house", "neo soul",
        "jazz fusion", "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk")
    private fun corpusLabel(value: String?): String? = value?.trim()?.lowercase(java.util.Locale.ROOT)
        ?.let { if (it == "post-punk") it else it.replace('-', ' ').replace('_', ' ') }
        ?.takeIf { it in corpusLabels }?.replace(' ', '_')

    fun begin(provider: ProviderKey?, surface: CatalogEditorialSurface?, operation: String, scope: String? = null, parent: Flow? = activeFlow.get()): Flow? {
        val target = sink ?: return null
        if (!target.enabled()) return null
        val source = when (provider) {
            BuiltInProviderKeys.APPLE_MUSIC_WEB -> "ams"
            BuiltInProviderKeys.MUSICBRAINZ -> "musicbrainz"
            BuiltInProviderKeys.ITUNES -> "itunes"
            BuiltInProviderKeys.DISCOGS -> "discogs"
            BuiltInProviderKeys.LISTENBRAINZ -> "listenbrainz"
            BuiltInProviderKeys.LASTFM -> "lastfm"
            null -> "none"
            else -> "other"
        }
        return Flow(target, "catalog_" + counter.incrementAndGet(), source, surface?.name ?: "unspecified", operation, scope?.let(::scopeRef) ?: parent?.scope, parent?.id,
            if (scope == null) parent?.scopeLabel else corpusLabel(scope))
    }

    internal class Flow(
        private val target: Sink,
        internal val id: String,
        private val provider: String,
        private val surface: String,
        private val operation: String,
        internal val scope: String?,
        private val parentId: String?,
        internal val scopeLabel: String?,
    ) {
        fun correlation(): Map<String, String> = buildMap {
            put("catalogFlow", id)
            scope?.let { put("genreRef", it) }
            scopeLabel?.let { put("genreLabel", it) }
            parentId?.let { put("parentCatalogFlow", it) }
        }
        val detailed: Boolean get() = target.enabled() && target.detailEnabled()
        private fun base(stage: String, reason: String) = linkedMapOf("catalogFlow" to id, "catalogProvider" to provider,
            "surface" to surface, "operation" to operation, "stage" to stage, "reason" to reason).apply {
            scope?.let { put("genreRef", it) }
            scopeLabel?.let { put("genreLabel", it) }
            parentId?.let { put("parentCatalogFlow", it) }
        }

        fun attributes(stage: String, reason: String, values: Map<String, String>) {
            if (!target.enabled()) return
            val fields = base(stage, reason)
            fields.putAll(values)
            target.record(fields)
        }

        fun snapshot(stage: String, reason: String, shelves: List<HomeShelf>) {
            if (!target.enabled()) return
            val fields = base(stage, reason)
            fields["snapshotRef"] = snapshotRef(shelves)
            fields["outputCount"] = shelves.sumOf { it.items.size }.toString()
            fields["moduleCount"] = shelves.size.toString()
            target.record(fields)
            // Detailed snapshots retain exact per-module identity and order in
            // one compact event instead of emitting a separate success event
            // for every card at every composition/publication stage.
            if (detailed) shelves.forEachIndexed { index, shelf ->
                val moduleFields = base(stage + "_module", reason)
                moduleFields["role"] = shelf.catalogRole?.moduleId ?: "untyped"
                moduleFields["moduleRef"] = scopeRef(buildString {
                    append(shelf.catalogRole?.moduleId.orEmpty()).append('|')
                    append(shelf.moreBrowseId.orEmpty()).append('|')
                    append(shelf.moreParams.orEmpty()).append('|')
                    append(shelf.subtitle)
                })
                moduleFields["position"] = index.toString()
                moduleFields["cardCount"] = shelf.items.size.toString()
                moduleFields["artworkDeclared"] = shelf.items.count {
                    !it.thumbnailUrl.isNullOrBlank()
                }.toString()
                val maxCardRefs = 128
                moduleFields["cardRefs"] = shelf.items.take(maxCardRefs).joinToString(",") { item ->
                    item.browseId?.takeIf { isPublicRoute(it) }?.let { route -> scopeRef(route) } ?: "unknown"
                }
                moduleFields["cardRefsOmitted"] = (shelf.items.size - maxCardRefs).coerceAtLeast(0).toString()
                target.record(moduleFields)
            }
        }

        fun card(stage: String, reason: String, item: ShelfItem, shelf: HomeShelf, position: Int? = null) {
            if (!detailed) return
            val route = item.browseId.orEmpty()
            // Only public native editorial identities, never local files or account content.
            if (!isPublicRoute(route)) return
            val fields = base(stage, reason)
            fields["role"] = shelf.catalogRole?.moduleId ?: "untyped"
            if (route.isNotBlank()) fields["cardRef"] = scopeRef(route)
            item.thumbnailUrl?.takeIf(String::isNotBlank)?.let { fields["imageRef"] = scopeRef(it) }
            fields["artworkDeclared"] = (!item.thumbnailUrl.isNullOrBlank()).toString()
            position?.let { fields["position"] = it.toString() }
            target.record(fields)
        }
        fun event(stage: String, reason: String, input: Int? = null, output: Int? = null,
                  shelf: HomeShelf? = null, position: Int? = null,
                  counts: Map<String, Int> = emptyMap(), candidate: String? = null) {
            if (!target.enabled()) return
            val fields = base(stage, reason)
            input?.let { fields["inputCount"] = it.toString() }
            output?.let { fields["outputCount"] = it.toString() }
            shelf?.let {
                fields["role"] = it.catalogRole?.moduleId ?: "untyped"
                fields["cards"] = it.items.size.toString()
                fields["artworkDeclared"] = it.items.count { card -> !card.thumbnailUrl.isNullOrBlank() }.toString()
                fields["nativeDestination"] = (!it.moreBrowseId.isNullOrBlank()).toString()
            }
            position?.let { fields["position"] = it.toString() }
            counts.forEach { (key, value) -> fields[key] = value.toString() }
            if (candidate != null && detailed) fields["candidateRef"] = scopeRef(candidate)
            target.record(fields)
        }
    }
}
