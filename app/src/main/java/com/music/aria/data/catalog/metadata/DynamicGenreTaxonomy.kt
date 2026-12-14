package com.music.aria.data.catalog.metadata

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebGenre
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderKey
import java.text.Normalizer
import java.util.Locale

internal enum class NativeGenreEvidence { NATIVE_TAXONOMY, VERIFIED_METADATA }
internal enum class NativeGenreKind { GENRE, STYLE, UNSPECIFIED }

/** Native identity is scoped to provider and market, never to a translated label. */
internal data class NativeGenreKey(
    val provider: ProviderKey,
    val storefront: String?,
    val nativeId: String,
    val kind: NativeGenreKind,
)

internal data class NativeGenreObservation(
    val key: NativeGenreKey,
    val title: String,
    val evidence: NativeGenreEvidence,
    val parent: NativeGenreKey? = null,
)

/** Normalization does not assert musical equivalence or translate a name. */
internal fun nativeGenreLabelKey(raw: String?): String? {
    if (raw == null || raw.length !in 1..80 || raw.any { Character.isISOControl(it) }) return null
    val label = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        .replace(Regex("\\s+"), " ")
    if (label.length !in 2..80 || label.none(Char::isLetter) ||
        label.any { !it.isLetterOrDigit() && it !in " -&/+'’().," }) return null
    return label.lowercase(Locale.ROOT)
}

/** Pure revocable snapshot. Only reported, resolved, acyclic parent links
 * survive. A partial set is not a claim of exhaustive provider coverage. */
internal fun dynamicNativeGenres(
    observations: List<NativeGenreObservation>,
    admittedProviders: Set<ProviderKey>,
): List<NativeGenreObservation> {
    val valid = observations.filter { row ->
        row.key.provider in admittedProviders &&
            (row.key.storefront == null || row.key.storefront.matches(Regex("[a-z]{2}"))) &&
            row.key.nativeId.length in 1..160 &&
            row.key.nativeId.none { Character.isISOControl(it) } &&
            nativeGenreLabelKey(row.title) != null
    }.groupBy { it.key }.mapNotNull { (_, rows) ->
        if (rows.map { nativeGenreLabelKey(it.title) }.distinct().size != 1 ||
            rows.mapNotNull { it.parent }.distinct().size > 1) null
        else rows.first().copy(parent = rows.firstNotNullOfOrNull { it.parent })
    }.associateBy { it.key }
    fun validParent(row: NativeGenreObservation): NativeGenreKey? {
        val parent = row.parent ?: return null
        val visited = hashSetOf(row.key)
        var next: NativeGenreKey? = parent
        while (next != null) {
            if (next.provider != row.key.provider || next.storefront != row.key.storefront ||
                !visited.add(next)) return null
            val observed = valid[next] ?: return null
            next = observed.parent
        }
        return parent
    }
    return valid.values.map { it.copy(parent = validParent(it)) }
        .sortedWith(compareBy<NativeGenreObservation> { nativeGenreLabelKey(it.title).orEmpty() }
            .thenBy { it.key.nativeId })
}

/** iTunes primaryGenreName from verified products; not a complete taxonomy. */
internal fun observedItunesGenres(
    rows: List<ItunesEditorialRelease>, storefront: String,
): List<NativeGenreObservation> = rows.filter {
    it.storefront == storefront && it.appleCollectionId > 0L &&
        it.appleScopedId == "itunes:$storefront:album:${it.appleCollectionId}" &&
        it.artistId?.let { id -> id > 0L } == true &&
        it.title.isNotBlank() && it.artistName.isNotBlank()
}.groupBy { it.appleScopedId }.values.mapNotNull { observations ->
    val first = observations.first()
    // Artwork upgrades or optional enrichment may differ across admitted
    // snapshots. They do not contradict a genre observation. Conflicting
    // product identity or genre labels, however, must withdraw that evidence.
    if (observations.any {
            it.artistId != first.artistId || it.title.trim() != first.title.trim() ||
                it.artistName.trim() != first.artistName.trim()
        } || observations.mapNotNull { it.upc?.takeIf(String::isNotBlank) }.distinct().size > 1)
        return@mapNotNull null
    val labels = observations.mapNotNull { nativeGenreLabelKey(it.genre) }.distinct()
    val label = labels.singleOrNull() ?: return@mapNotNull null
    val title = observations.firstNotNullOfOrNull { it.genre?.takeIf { name -> nativeGenreLabelKey(name) == label } }
        ?: return@mapNotNull null
    NativeGenreObservation(
        NativeGenreKey(BuiltInProviderKeys.ITUNES, storefront, label, NativeGenreKind.UNSPECIFIED),
        title.trim(), NativeGenreEvidence.VERIFIED_METADATA,
    )
}.let { dynamicNativeGenres(it, setOf(BuiltInProviderKeys.ITUNES)) }

internal fun observedAmsGenres(
    rows: List<AppleMusicWebGenre>, storefront: String,
): List<NativeGenreObservation> = rows.filter {
    it.storefront == storefront && it.id.matches(Regex("[0-9]{1,12}")) &&
        // Global music root is not a navigable musical style.
        nativeGenreLabelKey(it.title) !in setOf("music", "música")
}.map {
    NativeGenreObservation(
        NativeGenreKey(BuiltInProviderKeys.APPLE_MUSIC_WEB, storefront, it.id, NativeGenreKind.GENRE),
        it.title, NativeGenreEvidence.NATIVE_TAXONOMY,
    )
}.let { dynamicNativeGenres(it, setOf(BuiltInProviderKeys.APPLE_MUSIC_WEB)) }

/** Provider-scoped destinations are not interchangeable genre predicates. */
internal const val ITUNES_NATIVE_GENRE_PREFIX = "itunes-native:"

internal fun itunesNativeGenreLabel(tag: String): String? =
    tag.takeIf { it.startsWith(ITUNES_NATIVE_GENRE_PREFIX) }
        ?.removePrefix(ITUNES_NATIVE_GENRE_PREFIX)
        ?.takeIf { nativeGenreLabelKey(it) == it }

internal fun itunesNativeGenreTag(row: NativeGenreObservation): String =
    ITUNES_NATIVE_GENRE_PREFIX + row.key.nativeId

internal fun itunesObservedGenreForTag(
    tag: String, rows: List<ItunesEditorialRelease>, storefront: String = "br",
): NativeGenreObservation? = itunesNativeGenreLabel(tag)?.let { label ->
    observedItunesGenres(rows, storefront).singleOrNull { it.key.nativeId == label }
}

internal const val AMS_NATIVE_GENRE_PREFIX = "ams-native:"

internal fun amsNativeGenreId(tag: String): String? =
    tag.takeIf { it.startsWith(AMS_NATIVE_GENRE_PREFIX) }
        ?.removePrefix(AMS_NATIVE_GENRE_PREFIX)
        ?.takeIf { it.matches(Regex("[0-9]{1,12}")) }

internal fun nativeGenreRouteProvider(tag: String): ProviderKey? = when {
    itunesNativeGenreLabel(tag) != null -> BuiltInProviderKeys.ITUNES
    amsNativeGenreId(tag) != null -> BuiltInProviderKeys.APPLE_MUSIC_WEB
    discogsNativeGenreKey(tag) != null -> BuiltInProviderKeys.DISCOGS
    musicBrainzNativeGenreId(tag) != null -> BuiltInProviderKeys.MUSICBRAINZ
    else -> null
}

internal const val DISCOGS_NATIVE_GENRE_PREFIX = "discogs-native:"

/** Discogs genre labels are query parameter values, not URL paths. Permit
 * the documented spaced slash separator (Funk / Soul), not path syntax. */
internal fun discogsNativeLabelKey(raw: String?): String? =
    nativeGenreLabelKey(raw)?.takeIf { label ->
        '/' !in label || ('/' !in label.replace(" / ", "") &&
            label.split(" / ").all { part -> part.any(Char::isLetter) &&
                part.firstOrNull()?.isLetterOrDigit() == true &&
                part.lastOrNull()?.isLetterOrDigit() == true })
    }

internal fun discogsNativeGenreKey(tag: String): Pair<NativeGenreKind,String>? {
    if (!tag.startsWith(DISCOGS_NATIVE_GENRE_PREFIX)) return null
    val parts = tag.removePrefix(DISCOGS_NATIVE_GENRE_PREFIX).split(':',limit=2)
    val kind = when (parts.firstOrNull()) {
        "genre" -> NativeGenreKind.GENRE
        "style" -> NativeGenreKind.STYLE
        else -> return null
    }
    val label = parts.getOrNull(1) ?: return null
    if (discogsNativeLabelKey(label) != label) return null
    return kind to label
}

internal fun discogsNativeGenreTag(row: NativeGenreObservation): String =
    DISCOGS_NATIVE_GENRE_PREFIX + (if (row.key.kind == NativeGenreKind.STYLE) "style:" else "genre:") + row.key.nativeId

/** Only hydrated Master classifications are observed, not index hints.
 * Co-occurrence in a Master does not establish a taxonomy parent edge. */
internal fun observedDiscogsGenres(
    rows: List<com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialCandidate>,
): List<NativeGenreObservation> {
    val observations = rows.filter {
        it.masterId > 0 && it.releaseId > 0 && it.title.isNotBlank() && it.artist.isNotBlank()
    }.groupBy { it.masterId }.values.flatMap { sameMaster ->
        val first = sameMaster.first()
        if (sameMaster.any { it.releaseId != first.releaseId ||
                it.nativeGenres.mapNotNull(::nativeGenreLabelKey).toSet() != first.nativeGenres.mapNotNull(::nativeGenreLabelKey).toSet() ||
                it.nativeStyles.mapNotNull(::nativeGenreLabelKey).toSet() != first.nativeStyles.mapNotNull(::nativeGenreLabelKey).toSet()
            }) return@flatMap emptyList()
        (first.nativeGenres.map { NativeGenreKind.GENRE to it } +
            first.nativeStyles.map { NativeGenreKind.STYLE to it }).mapNotNull { (kind,title) ->
            val label = discogsNativeLabelKey(title) ?: return@mapNotNull null
            NativeGenreObservation(NativeGenreKey(BuiltInProviderKeys.DISCOGS,null,label,kind),
                title.trim(),NativeGenreEvidence.VERIFIED_METADATA)
        }
    }
    return dynamicNativeGenres(observations,setOf(BuiltInProviderKeys.DISCOGS))
}

internal fun observedDiscogsGenreQuery(tag: String, observations: List<NativeGenreObservation>):
    com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery? {
    val (kind,label) = discogsNativeGenreKey(tag) ?: return null
    val row = observations.singleOrNull { it.key.provider == BuiltInProviderKeys.DISCOGS &&
        it.key.kind == kind && it.key.nativeId == label } ?: return null
    return com.music.aria.data.catalog.metadata.discogs.DiscogsEditorialQuery(
        row.title, isStyle = kind == NativeGenreKind.STYLE,
    ).takeIf { it.isValid() }
}

internal const val MB_NATIVE_GENRE_PREFIX = "mb-native:"

internal fun musicBrainzNativeGenreId(tag: String): String? =
    tag.takeIf { it.startsWith(MB_NATIVE_GENRE_PREFIX) }
        ?.removePrefix(MB_NATIVE_GENRE_PREFIX)
        ?.takeIf { it.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) }

internal fun musicBrainzNativeGenreTag(row: NativeGenreObservation): String =
    MB_NATIVE_GENRE_PREFIX + row.key.nativeId

/** Only names that the existing quoted MusicBrainz tag query can safely use. */
internal fun musicBrainzNativeQueryLabel(title: String): String? =
    nativeGenreLabelKey(title)?.takeIf {
        it.matches(Regex("^[\\p{L}\\p{N}][\\p{L}\\p{N} &/+'’().-]{1,79}$")) &&
            !it.contains("&&") && !it.endsWith("-") && !it.endsWith("&")
    }
