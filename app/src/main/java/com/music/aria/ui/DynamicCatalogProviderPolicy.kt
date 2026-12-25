package com.music.aria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.UiState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderCapability
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withPermit
import com.music.aria.data.catalog.provider.applemusicweb.*
import kotlinx.serialization.json.*
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.catalog.metadata.normalizedRecordingIsrc
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey

/**
 * Dynamic editorial acquisition is deliberately limited to AMS and MusicBrainz.
 * Input is already admitted, ordered discography authority. Do not grant
 * permission, mutate persisted preferences, or change native detail access.
 */
internal fun dynamicCatalogEditorialOrder(admittedDiscography: List<ProviderKey>): List<ProviderKey> =
    admittedDiscography.filter {
        it == BuiltInProviderKeys.APPLE_MUSIC_WEB || it == BuiltInProviderKeys.MUSICBRAINZ
    }.distinct()

/** Decoration is independent of editorial ownership. Only visible category
 * groups are warmed; switching tabs cancels the queue, not its admitted cache. */
@Composable
internal fun rememberDynamicCatalogGenreCovers(
    ordered: List<ProviderKey>,
    ams: AppleMusicWebEditorialUiState,
    session: AppleMusicWebEditorialUiSession,
    discovered: List<CanonicalExploreGenre>,
    active: CanonicalExploreGenre?,
    exploreVisible: Boolean,
    searchQuery: String?,
): Map<String, String> {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val enabled = BuiltInProviderKeys.APPLE_MUSIC_WEB in dynamicCatalogEditorialOrder(ordered) &&
        ProviderRuntime.gateOrNull()?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.APPLE_MUSIC_WEB) != null
    val categories = remember(discovered, active, exploreVisible, searchQuery) {
        val cards = when {
            exploreVisible && active != null -> canonicalExploreGenreRelationsShelf(active, discovered)?.items.orEmpty()
            exploreVisible -> canonicalExploreGenreShelf("", emptyMap(), discovered).items
            searchQuery != null -> canonicalExploreGenreSearchHits(searchQuery, discovered = discovered)
            else -> emptyList()
        }
        cards.mapNotNull { canonicalExploreGenreForBrowseId(it.browseId, discovered) }
    }
    val context = LocalContext.current.applicationContext
    val indexed = remember(context) {
        runCatching { context.assets.open("ams-genre-portraits.tsv").bufferedReader().use {
            parseAmsGenrePortraitIndex(it.readText())
        } }.getOrDefault(emptyMap())
    }
    LaunchedEffect(enabled, policy, categories, ams.genres, indexed) {
        session.purgeRevoked()
        if (enabled && categories.isNotEmpty()) {
            delay(100)
            val nativePortraits = amsExploreGenreCoverMap(ams.genres, artistsOnly = true)
            session.loadGenreArtwork(categories.filterNot { it.tag in nativePortraits || it.tag in indexed })
        }
    }
    if (!enabled) return emptyMap()
    // Read observable state to recompose when any individual cover arrives.
    val searched = remember(ams.genreArtwork, policy) { session.currentGenreArtwork() }
    val landing = remember(ams.genres) { amsExploreGenreCoverMap(ams.genres) }
    val portraits = remember(ams.genres) { amsExploreGenreCoverMap(ams.genres, artistsOnly = true) }
    return landing + searched + portraits + indexed
}


/** Missing MusicBrainz artwork only. Metadata equality is a visual nomination,
 * never a cross-provider identity assertion or a change to item actions. */
internal fun amsSupplementalArtworkKind(card: com.music.aria.data.model.ShelfItem):
    com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind? {
    if (card.videoId != null || safeAppleArtwork(card.thumbnailUrl) != null) return null
    val route = card.browseId.orEmpty()
    return when {
        route.startsWith("catalog:ARTIST:") -> com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST
        route.startsWith("catalog:RELEASE_GROUP:") || route.startsWith("catalog:RELEASE:") ->
            com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ALBUM
        route.startsWith("catalog:RECORDING:") -> com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG
        else -> null
    }
}

internal fun amsSupplementalArtwork(
    card: com.music.aria.data.model.ShelfItem,
    rows: List<com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem>,
    kind: com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind,
): String? {
    if (amsSupplementalArtworkKind(card) != kind) return null
    fun key(value: String?) = java.text.Normalizer.normalize(value.orEmpty().trim(),
        java.text.Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
    val title = if (kind == AppleMusicWebKind.ALBUM) artworkReleaseTitle(card.title) else key(card.title)
    val artist = key(card.subtitle)
    val isrc = card.recordingIsrc?.let { com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(it) }
    val matches = rows.filter { row ->
        row.storefront == "br" && row.kind == kind && title.isNotBlank() && (if (kind == AppleMusicWebKind.ALBUM) artworkReleaseTitle(row.title) else key(row.title)) == title &&
            (if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST)
                AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind
            else artist.isNotBlank() && key(row.artistName) == artist &&
                (if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.SONG)
                    amsSongStorefront(row.scopedId) == "br" &&
                        (isrc == null || com.music.aria.data.catalog.metadata.normalizedRecordingIsrc(row.isrc.orEmpty()) == isrc) &&
                        (card.recordingDurationMs == null || row.durationMillis == null ||
                            kotlin.math.abs(card.recordingDurationMs!! - row.durationMillis) <= 3000)
                else AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind))
    }.distinct()
    if (matches.groupBy { it.scopedId }.values.any { it.size != 1 }) return null
    // Homonyms must not get somebody else's portrait. Album editions and
    // recordings may share the same source image, never conflicting images.
    if (kind == com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind.ARTIST && matches.size != 1)
        return null
    // Multiple editions of the same explicitly identified recording may have
    // different images; prefer the oldest dated edition, never another ISRC.
    if (kind == AppleMusicWebKind.SONG && (isrc != null ||
        (matches.isNotEmpty() && matches.map { normalizedRecordingIsrc(it.isrc.orEmpty()) }.distinct().singleOrNull() != null))) {
        return matches.sortedWith(compareBy<AppleMusicWebItem> { it.releaseDate.orEmpty().ifBlank { "9999" } }
            .thenBy { it.id }).firstNotNullOfOrNull {
                safeAppleArtwork(appleMusicWebArtworkUrl(it.artworkUrl))
            }
    }
    return matches.map { com.music.aria.data.catalog.metadata.safeAppleArtwork(
        appleMusicWebArtworkUrl(it.artworkUrl))
    }.distinct().singleOrNull()
}

private val amsSupplementalArtworkWorkers = kotlinx.coroutines.sync.Semaphore(4)
private data class SourceArtworkResolution(val url:String?,val fallback:Boolean)

/** One queue per visible shelf surface. Exact IDs are batched before the
 * existing search fallback; never query MusicBrainz for a proven bridge hit. */
@Composable
internal fun rememberAmsSupplementalShelfArtwork(
    session: AppleMusicWebNativeCatalogSession, active: Boolean,
    state: UiState<List<HomeShelf>>? = null,
    scopeKey:String? = null,
): @Composable (com.music.aria.data.model.ShelfItem) -> String? {
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val gate = ProviderRuntime.gateOrNull()
    val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    val editorial = gate?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, provider)
    val search = gate?.open(ProviderCapability.CATALOG_SEARCH, provider)
    val context = LocalContext.current.applicationContext
    val recordingIndex = remember(context) {
        runCatching { context.assets.open("ams-recording-artwork.tsv").bufferedReader().use {
            parseAmsRecordingArtworkIndex(it.readText())
        } }.getOrDefault(emptyMap())
    }
    val pending=remember(session,active,scopeKey,gate,policy){
        kotlinx.coroutines.channels.Channel<com.music.aria.data.model.ShelfItem>(128)
    }
    val resolved=remember(pending){androidx.compose.runtime.mutableStateMapOf<com.music.aria.data.model.ShelfItem,SourceArtworkResolution>()}
    val blocked=remember(pending){androidx.compose.runtime.mutableStateOf(false)}
    LaunchedEffect(pending,active,gate,policy) {
        if(!active || gate==null || editorial==null)return@LaunchedEffect
        fun current()=ProviderRuntime.gateOrNull()===gate && gate.accept(editorial)
        for(first in pending) {
            if(!current())break
            delay(100) // coalesce mounted cards in the same composition/frame
            val batch=linkedSetOf(first)
            while(batch.size<60){val next=pending.tryReceive().getOrNull()?:break;batch.add(next)}
            val cards=batch.filterNot{resolved.containsKey(it)}
            if(cards.isEmpty())continue
            if(blocked.value) { cards.forEach{resolved[it]=SourceArtworkResolution(null,false)};continue }
            val result=session.sourceArtworkBatch(cards)
            if(!current())break
            val terminal=result==com.music.aria.data.providers.ProviderCallResult.Denied ||
                result==com.music.aria.data.providers.ProviderCallResult.Stale ||
                (result is com.music.aria.data.providers.ProviderCallResult.Failed &&
                    (result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429))
            if(terminal)blocked.value=true
            val images=(result as? com.music.aria.data.providers.ProviderCallResult.Success)?.value.orEmpty()
            cards.forEach{card->resolved[card]=SourceArtworkResolution(images[card],!terminal)}
        }
    }
    return { card ->
        if (!active || gate == null || editorial == null ||
            !gate.accept(editorial) || amsSupplementalArtworkKind(card) == null) null
        else indexedAmsRecordingArtwork(card,recordingIndex) ?: androidx.compose.runtime.key(card,pending,gate,policy) {
            val cached=session.cachedShelfArtwork(card)
            val decision=resolved[card]
            LaunchedEffect(card,pending) {
                if(cached==null && !resolved.containsKey(card) && !blocked.value)pending.send(card)
            }
            if(cached!=null)cached
            else if(decision?.url!=null)decision.url
            else if(decision?.fallback==true && !blocked.value && search!=null && gate.accept(search)) {
                androidx.compose.runtime.produceState<String?>(null,card,pending) {
                    fun authorized()=ProviderRuntime.gateOrNull()===gate && gate.accept(editorial) && gate.accept(search) && !blocked.value
                    val result=amsSupplementalArtworkWorkers.withPermit {
                        if(!authorized())com.music.aria.data.providers.ProviderCallResult.Denied
                        else session.supplementalShelfArtwork(card)
                    }
                    if(authorized() && result is com.music.aria.data.providers.ProviderCallResult.Success)value=result.value
                    if(result==com.music.aria.data.providers.ProviderCallResult.Denied ||
                        result==com.music.aria.data.providers.ProviderCallResult.Stale ||
                        (result is com.music.aria.data.providers.ProviderCallResult.Failed &&
                            (result.cause as? AppleMusicWebHttpException)?.status in setOf(401,403,429)))blocked.value=true
                }.value
            } else null
        }
    }
}

internal data class AmsCategoryArtwork(val url: String, val portrait: Boolean)

/** Verified MB metadata for artwork matching; source routes and actions remain MB. */
internal data class AmsMbArtworkEvidence(
    val title: String, val credit: String, val isrcs: Set<String>,
    val durationMs: Long?, val releaseTitles: Set<String>, val barcodes: Set<String>,
    val linkedSongIds: List<String> = emptyList(),
    val linkedAlbumIds: List<String> = emptyList(),
)

private fun JsonObject.artString(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.artRows(key: String): List<JsonObject> =
    (get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
private fun artworkText(value: String?) = java.text.Normalizer.normalize(value.orEmpty().trim(),
    java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), " ")
private fun artworkReleaseTitle(value: String?) = artworkText(value).replace(Regex("""\s+-\s+(single|ep)$"""), "")
private fun artworkBarcode(value: String?) = value?.trim()?.takeIf {
    it.length in 8..14 && it.all(Char::isDigit)
}?.trimStart('0')?.takeIf { it.isNotEmpty() }

/** Only explicit provider links from an exact MB recording response. An album
 * page without an i query parameter is never a recording ID. */
internal fun amsLinkedSongIds(relations: List<JsonObject>): List<String> {
    val idPattern = Regex("[1-9][0-9]{0,11}")
    return relations.mapNotNull { relation ->
        if (relation.artString("target-type") != "url" ||
            relation.artString("type") !in setOf("streaming","free streaming","purchase for download") ||
            (relation["ended"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
        val raw = (relation["url"] as? JsonObject)?.artString("resource") ?: return@mapNotNull null
        if (raw.length > 2048 || raw.any(Char::isISOControl)) return@mapNotNull null
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return@mapNotNull null
        if (uri.scheme != "https" || uri.host !in setOf("music.apple.com","itunes.apple.com") ||
            uri.rawUserInfo != null || uri.port != -1 || uri.rawFragment != null) return@mapNotNull null
        val segments = uri.rawPath.orEmpty().trim('/').split('/')
        if (segments.size !in 3..5 || !Regex("[a-z]{2}").matches(segments[0]) ||
            segments.any(String::isBlank)) return@mapNotNull null
        val queryIds = uri.rawQuery.orEmpty().split('&').filter { it.startsWith("i=") }
            .map { it.removePrefix("i=") }
        val id = when (segments[1]) {
            "album" -> queryIds.singleOrNull()
            "song" -> segments.last().removePrefix("id").takeIf { queryIds.isEmpty() }
            else -> null
        }
        id?.takeIf(idPattern::matches)
    }.distinct().take(4)
}

internal fun parseAmsMbArtworkEvidence(raw: String, mbid: String, entityType: String? = null): AmsMbArtworkEvidence? = runCatching {
    val row = Json.parseToJsonElement(raw).jsonObject
    if (!row.artString("id").equals(mbid, ignoreCase = true)) return null
    if ((row["video"] as? JsonPrimitive)?.booleanOrNull == true) return null
    val title = row.artString("title")?.takeIf { it.isNotBlank() } ?: return null
    val credit = row.artRows("artist-credit").joinToString("") { c ->
        (c.artString("name") ?: (c["artist"] as? JsonObject)?.artString("name").orEmpty()) +
            c.artString("joinphrase").orEmpty()
    }.trim()
    if (credit.isBlank()) return null
    val releases = row.artRows("releases").filter { it.artString("status").equals("Official", true) }
    AmsMbArtworkEvidence(title, credit,
        (row["isrcs"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::normalizedRecordingIsrc) }.toSet(),
        row.artString("length")?.toLongOrNull()?.takeIf { it > 0 },
        releases.mapNotNull { it.artString("title")?.let(::artworkText) }.toSet(),
        (releases.mapNotNull { artworkBarcode(it.artString("barcode")) } + listOfNotNull(artworkBarcode(row.artString("barcode")))).toSet(),
        linkedSongIds = if (entityType == "recording") amsLinkedSongIds(row.artRows("relations")) else emptyList(),
        linkedAlbumIds = if (entityType == "release") {
            val active = JsonArray(row.artRows("relations").filter {
                (it["ended"] as? JsonPrimitive)?.booleanOrNull != true
            })
            com.music.aria.data.catalog.metadata.musicBrainzAppleReleaseAlbumIds(active)
                .map(Long::toString).filter { it.length <= 12 }.take(4)
        } else emptyList(),
    )
}.getOrNull()

internal suspend fun readAmsMbArtworkEvidence(card: com.music.aria.data.model.ShelfItem): AmsMbArtworkEvidence? {
    val route = card.browseId.orEmpty().split(':')
    if (route.size != 3 || route[0] != "catalog") return null
    val id = runCatching { java.util.UUID.fromString(route[2]).toString() }.getOrNull() ?: return null
    val type = when (route[1]) {
        "RECORDING" -> "recording"
        "RELEASE" -> "release"
        "RELEASE_GROUP" -> "release-group"
        else -> return null
    }
    val inc = when (type) {
        "recording" -> "isrcs+artist-credits+releases+url-rels"
        "release-group" -> "artist-credits+releases"
        else -> "artist-credits+url-rels"
    }
    val gate = ProviderRuntime.gateOrNull() ?: return null
    val ticket = gate.open(ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ) ?: return null
    val raw = try { MusicBrainzClient().get("$type/$id", mapOf("fmt" to "json", "inc" to inc),
        capability = ProviderCapability.IDENTITY) }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { return null }
    if (ProviderRuntime.gateOrNull() !== gate || !gate.accept(ticket)) return null
    return parseAmsMbArtworkEvidence(raw, id, type)
}

/** Strong evidence can bind different AMS editions of the same recording.
 * Without ISRC/UPC, preserve the existing strict ambiguity fence. */
internal fun amsIdentityArtworkRows(
    evidence: AmsMbArtworkEvidence, rows: List<AppleMusicWebItem>, kind: AppleMusicWebKind,
): List<AppleMusicWebItem> {
    val candidates = rows.filter { row ->
        row.kind == kind && row.storefront == "br" &&
            (if (kind == AppleMusicWebKind.ALBUM) artworkReleaseTitle(row.title) == artworkReleaseTitle(evidence.title)
                else artworkText(row.title) == artworkText(evidence.title)) &&
            artworkText(row.artistName) == artworkText(evidence.credit) &&
            if (kind == AppleMusicWebKind.SONG) amsSongStorefront(row.scopedId) == "br"
            else AppleMusicWebNativeRoute.parse(row.scopedId)?.kind == kind
    }.groupBy { it.scopedId }.values.mapNotNull { group -> group.distinct().singleOrNull() }
    val strong = when (kind) {
        AppleMusicWebKind.SONG -> candidates.filter { row ->
            normalizedRecordingIsrc(row.isrc.orEmpty()) in evidence.isrcs &&
                (evidence.durationMs == null || row.durationMillis == null ||
                    kotlin.math.abs(evidence.durationMs - row.durationMillis) <= 3000)
        }
        AppleMusicWebKind.ALBUM -> candidates.filter { artworkBarcode(it.upc) in evidence.barcodes }
        else -> emptyList()
    }
    if (strong.isNotEmpty()) return strong.sortedWith(
        compareByDescending<AppleMusicWebItem> { artworkText(it.albumName) in evidence.releaseTitles }
            .thenBy { it.releaseDate.orEmpty().ifBlank { "9999" } }.thenBy { it.id })
    if (kind == AppleMusicWebKind.SONG && evidence.isrcs.isNotEmpty() ||
        kind == AppleMusicWebKind.ALBUM && evidence.barcodes.isNotEmpty()) return emptyList()
    // With no identifier available, require identical credit and duration for
    // recordings, or exactly one release result. Never pick an arbitrary name hit.
    val fallback = if (kind == AppleMusicWebKind.SONG && evidence.durationMs != null)
        candidates.filter { it.durationMillis != null && kotlin.math.abs(evidence.durationMs - it.durationMillis) <= 2000 }
    else candidates
    return fallback.takeIf { it.size == 1 }.orEmpty()
}

/** Exact MB ID lookup, not an artist search by genre label. The signed shard
 * supplies membership and AMS supplies the visual, never an action identity. */
internal suspend fun readAmsIndexArtistName(mbid: java.util.UUID): String? {
    val gate = ProviderRuntime.gateOrNull() ?: return null
    val ticket = gate.open(ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ) ?: return null
    val raw = try { MusicBrainzClient().get("artist/$mbid", mapOf("fmt" to "json"),
        capability = ProviderCapability.IDENTITY) }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { return null }
    if (ProviderRuntime.gateOrNull() !== gate || !gate.accept(ticket)) return null
    return parseAmsIndexArtistName(raw, mbid.toString())
}

internal fun parseAmsIndexArtistName(raw: String, mbid: String): String? = runCatching {
    val root = Json.parseToJsonElement(raw).jsonObject
    if (!root.artString("id").equals(mbid, true)) null
    else root.artString("name")?.trim()?.takeIf { it.isNotBlank() && it.length <= 240 && it.none(Char::isISOControl) }
}.getOrNull()

/** Reviewed visual nominations for common styles, never source genre identity,
 * chart evidence or playback. Exact AMS artist resolution is still required. */
internal fun amsGenrePortraitNominations(tag: String): List<String> = when (tag) {
    "classical" -> listOf("Yo-Yo Ma", "Lang Lang", "Martha Argerich")
    "ambient" -> listOf("Brian Eno", "Stars of the Lid")
    "folk" -> listOf("Joni Mitchell", "Bob Dylan")
    "country" -> listOf("Dolly Parton", "Johnny Cash")
    "funk" -> listOf("James Brown", "Parliament")
    "disco" -> listOf("Donna Summer", "Chic")
    "rnb" -> listOf("Usher", "Alicia Keys")
    "heavy metal" -> listOf("Judas Priest", "Iron Maiden")
    "thrash metal" -> listOf("Metallica", "Megadeth", "Slayer")
    "death metal" -> listOf("Death", "Cannibal Corpse")
    "black metal" -> listOf("Emperor", "Immortal")
    "doom metal" -> listOf("Candlemass", "Saint Vitus")
    "progressive metal" -> listOf("Dream Theater", "Opeth", "Haken")
    "djent" -> listOf("Meshuggah", "Tesseract", "Periphery")
    "power metal" -> listOf("Blind Guardian", "Helloween")
    "groove metal" -> listOf("Pantera", "Lamb of God")
    "metalcore" -> listOf("Killswitch Engage", "Architects")
    "deathcore" -> listOf("Whitechapel", "Suicide Silence")
    "symphonic metal" -> listOf("Nightwish", "Epica")
    "nu metal" -> listOf("Korn", "Linkin Park")
    "bebop" -> listOf("Charlie Parker", "Dizzy Gillespie")
    "cool jazz" -> listOf("Miles Davis", "Chet Baker")
    "jazz fusion" -> listOf("Herbie Hancock", "Weather Report")
    "smooth jazz" -> listOf("George Benson", "Kenny G")
    "v-pop" -> listOf("Sơn Tùng M-TP", "Mỹ Tâm")
    else -> emptyList()
}
