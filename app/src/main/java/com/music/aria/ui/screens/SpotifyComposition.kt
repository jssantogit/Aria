package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.spotify.Entry
import com.music.aria.data.catalog.provider.spotify.Key
import com.music.aria.data.catalog.provider.spotify.Section
import com.music.aria.data.model.CatalogShelfRole
import kotlin.math.abs

internal const val SPOTIFY_VISIBLE_PAGE = 20

internal data class SpotifyPageReveal(val limit: Int,val fetch: Boolean)
internal fun spotifyRevealNext(limit:Int,buffered:Int,hasCursor:Boolean):SpotifyPageReveal? {
    if(buffered<=limit && !hasCursor)return null
    val next=(limit+SPOTIFY_VISIBLE_PAGE).coerceAtMost(1_000_020)
    if(next<=limit)return null
    return SpotifyPageReveal(next,buffered<next && hasCursor)
}

internal enum class SpotifySlot(val label: String) {
    HOME("Início"), EXPLORE("Explorar"),
    GENRE("Gêneros e subgêneros"), SEARCH("Busca confirmada"),
    ARTIST("Páginas de artistas"), ALBUM("Páginas de álbuns"),
    TRACK("Menu de faixas"), RECOMMENDATIONS("Sugestões pela faixa atual"),
    PODCASTS("Podcasts e episódios"), ART("Capas"),
    CHARTS("Paradas"), EDITORIAL("Seleções editoriais"),
    RELATIONS("Relações e descobertas"), CREDITS("Créditos de faixas"),
    CONCERTS("Shows"), PROFILE("Perfis e listas públicas")
}

internal class SpotifyOptions(val active: Boolean, val disabled: Set<String>) {
    fun allows(slot: SpotifySlot) = active && slot.name !in disabled
    val art get() = allows(SpotifySlot.ART)
    fun allowsKey(key: Key): Boolean = active && when(key.kind) {
        Kind.SHOW, Kind.EPISODE -> allows(SpotifySlot.PODCASTS)
        Kind.CONCERT -> allows(SpotifySlot.CONCERTS)
        Kind.USER -> allows(SpotifySlot.PROFILE)
        else -> true
    }
    fun allowsQuery(query: Query): Boolean = active && (query.key?.let(::allowsKey) != false) && when(query.op) {
        Operation.ARTIST_RELATED, Operation.SIMILAR_ALBUMS -> allows(SpotifySlot.RELATIONS)
        Operation.ARTIST_CONCERTS -> allows(SpotifySlot.CONCERTS)
        Operation.CREDITS -> allows(SpotifySlot.CREDITS)
        Operation.PROFILE -> allows(SpotifySlot.PROFILE)
        Operation.COLORS -> art
        else -> true
    }
    fun allowsSection(section: Section): Boolean = active && when(section) {
        Section.SHOWS, Section.EPISODES -> allows(SpotifySlot.PODCASTS)
        Section.RELATED, Section.RECOMMENDED, Section.DISCOVERED -> allows(SpotifySlot.RELATIONS)
        Section.EVENTS -> allows(SpotifySlot.CONCERTS)
        Section.RECENT_ARTISTS -> allows(SpotifySlot.PROFILE)
        else -> true
    }
    fun entries(section: Section, page: Page): List<Entry> =
        if (!allowsSection(section)) emptyList() else page.groups[section].orEmpty()
            .filter { it.available != false && allowsKey(it.key) }
}

/** The exact source query and section own the expansion. Never expand an
 * artist's album shelf into the entire artist page or a mixed search result. */
internal data class SpotifyRoom(
    val title: String, val entries: List<Entry>, val more: Query?,
    val section: Section? = null, val sourcePage: Page? = null,
    val role: CatalogShelfRole? = null,
)
internal fun spotifyTerm(title: String, artist: String) =
    listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" ").take(200).trim()

internal fun spotifySingleSection(op: Operation): Section? = when(op) {
    Operation.ARTIST_DISCOGRAPHY -> Section.DISCOGRAPHY
    Operation.ARTIST_RELATED -> Section.RELATED
    Operation.SIMILAR_ALBUMS -> Section.RECOMMENDED
    Operation.ARTIST_CONCERTS -> Section.EVENTS
    Operation.SHOW_EPISODES -> Section.EPISODES
    else -> null
}

internal fun spotifySectionRole(section: Section): CatalogShelfRole? = when(section) {
    Section.TRACKS, Section.TOP, Section.MEMBERS -> CatalogShelfRole.GENRE_STYLE_SONGS
    Section.ARTISTS, Section.RELATED, Section.RECENT_ARTISTS -> CatalogShelfRole.GENRE_FEATURED_ARTISTS
    Section.ALBUMS, Section.DISCOGRAPHY, Section.EDITIONS, Section.MORE_ALBUMS,
    Section.RECOMMENDED, Section.COMPILATIONS, Section.APPEARS, Section.POPULAR -> CatalogShelfRole.GENRE_ALBUMS
    Section.SINGLES -> CatalogShelfRole.GENRE_SINGLES_EPS
    Section.LATEST -> CatalogShelfRole.GENRE_RELEASES
    Section.PLAYLISTS, Section.CURATED, Section.FEATURING, Section.DISCOVERED -> CatalogShelfRole.GENRE_PLAYLISTS
    else -> null
}

internal fun spotifyExactTrack(candidates: List<Entry>, title: String, credit: String, duration: Long): Entry? {
    if (title.isBlank() || credit.isBlank() || duration <= 0) return null
    fun norm(value: String?) = java.text.Normalizer.normalize(value.orEmpty().trim(),java.text.Normalizer.Form.NFKC)
        .lowercase(java.util.Locale.ROOT).replace(Regex("\\s+")," ")
    return candidates.filter { it.key.kind == Kind.TRACK && it.available != false }.distinctBy { it.key }.singleOrNull {
        norm(it.title) == norm(title) && norm(it.credit) == norm(credit) &&
            it.durationMs != null && abs(it.durationMs - duration) <= 2000
    }
}

private fun chartLabel(name: String) = when(name) {
    "Top 50 - Global" -> "Top 50 global"
    "Top 50 - USA" -> "Top 50 dos EUA"
    "Top Songs - Global" -> "Mais ouvidas no mundo"
    "Today's Top Hits" -> "Hits do momento"
    else -> name
}

internal suspend fun spotifyRooms(
    options: SpotifyOptions, area: CatalogArea, title: String, credit: String,
    duration: Long, signed: Boolean, sourceId: String? = null,
    publish: (List<SpotifyRoom>) -> Unit = {}, load: suspend (Query) -> Page?
): List<SpotifyRoom> {
    if (!options.allows(SpotifySlot.valueOf(area.name))) return emptyList()
    val rooms = mutableListOf<SpotifyRoom>()
    suspend fun fetch(query: Query): Page? = if (options.allowsQuery(query)) load(query) else null
    fun add(label: String, entries: List<Entry>, query: Query?, section: Section? = null, page: Page? = null) {
        // Do not delete an album from the discography because it is also
        // the latest release. Playlist positions remain ordered occurrences.
        val eligible = entries.filter { it.available != false && options.allowsKey(it.key) }
        val visible = (if(section == Section.MEMBERS) eligible else eligible.distinctBy { it.key }).take(SPOTIFY_VISIBLE_PAGE)
        if (visible.isNotEmpty()) {
            rooms += SpotifyRoom(label,visible,query,section,page,section?.let(::spotifySectionRole))
            publish(rooms.toList())
        }
    }
    fun group(page: Page, query: Query, section: Section, label: String = section.spotifyLabel()) {
        if (options.allowsSection(section)) add(label,options.entries(section,page),query,section,page)
    }
    fun groups(page: Page, query: Query, sections: List<Section>) {
        for (section in sections) group(page,query,section)
    }
    if (area == CatalogArea.HOME || area == CatalogArea.EXPLORE) {
        val eligible = chartPlaylists.entries.filter { (name,_) ->
            if (name == "Today's Top Hits") options.allows(SpotifySlot.EDITORIAL) else options.allows(SpotifySlot.CHARTS)
        }
        if (area == CatalogArea.HOME) {
            // Two intentionally different sources, not four overlapping feeds.
            for ((name,key) in eligible.filter { it.key in setOf("Top 50 - Global","Today's Top Hits") }) {
                val query = Query.forKey(key)
                fetch(query)?.let { group(it,query,Section.MEMBERS,chartLabel(name)) }
            }
        } else {
            val exact = eligible.mapNotNull { (_,key) ->
                fetch(Query.forKey(key))?.subject?.takeIf { it.key == key }
            }
            if (exact.isNotEmpty()) {
                val page = Page(groups = mapOf(Section.PLAYLISTS to exact))
                add("Paradas e seleções",exact,null,Section.PLAYLISTS,page)
            }
        }
        return rooms
    }
    if (title.isBlank() && sourceId.isNullOrBlank()) return rooms
    val exact = Key.parse(sourceId)?.takeIf(options::allowsKey)
    if (area == CatalogArea.SEARCH) {
        val link = Key.parse(title)
        if (link != null) {
            if (link.kind.op == null || (!signed && link.kind == Kind.USER) || !options.allowsKey(link)) return rooms
            val query = Query.forKey(link)
            val page = fetch(query) ?: return rooms
            add("Resultado do link",listOfNotNull(page.subject),query)
            group(page,query,Section.EPISODES)
            return rooms
        }
    }
    // A cross-provider name match is not an artist or release identity.
    // Direct Spotify routes can expose the whole verified detail, including
    // public links without an account; contextual candidates stay separate.
    if (area in setOf(CatalogArea.ARTIST,CatalogArea.ALBUM) && exact?.kind ==
        (if(area == CatalogArea.ARTIST) Kind.ARTIST else Kind.ALBUM)) {
        val identity = requireNotNull(exact)
        val details = Query.forKey(identity)
        val info = fetch(details) ?: return rooms
        val sections = if(area == CatalogArea.ARTIST) listOf(Section.PICK,Section.LATEST,
            Section.TOP,Section.POPULAR,Section.ALBUMS,Section.SINGLES,Section.COMPILATIONS,
            Section.APPEARS,Section.CURATED,Section.FEATURING,Section.DISCOVERED,Section.RELATED,
            Section.EVENTS) else listOf(Section.MEMBERS,Section.EDITIONS,Section.MORE_ALBUMS,Section.ARTISTS)
        groups(info,details,sections)
        if (signed && area == CatalogArea.ARTIST) {
            val all = Query(Operation.ARTIST_DISCOGRAPHY,identity.id)
            fetch(all)?.let { group(it,all,Section.DISCOGRAPHY) }
        }
        return rooms
    }
    if (!signed) return rooms
    if (area == CatalogArea.RECOMMENDATIONS && (!options.allows(SpotifySlot.RELATIONS) ||
        credit.isBlank() || duration <= 0)) return rooms
    val term = spotifyTerm(title,if (area == CatalogArea.SEARCH) "" else credit)
    if (term.isBlank()) return rooms
    val query = Query(Operation.SEARCH,term)
    val page = fetch(query) ?: return rooms
    when (area) {
        CatalogArea.SEARCH -> {
            val sections = when (credit) {
                "SONGS" -> listOf(Section.TRACKS)
                "PLAYLISTS" -> listOf(Section.PLAYLISTS)
                "ARTISTS" -> listOf(Section.ARTISTS)
                "ALBUMS" -> listOf(Section.ALBUMS)
                "ALL" -> listOf(Section.TRACKS,Section.ARTISTS,Section.ALBUMS,Section.PLAYLISTS,Section.SHOWS,Section.EPISODES)
                else -> emptyList()
            }
            groups(page,query,sections)
        }
        CatalogArea.GENRE -> group(page,query,Section.PLAYLISTS,"Playlists para “$title”")
        CatalogArea.RECOMMENDATIONS -> {
            val match = spotifyExactTrack(options.entries(Section.TRACKS,page),title,credit,duration) ?: return rooms
            val similar = Query(Operation.SIMILAR_ALBUMS,match.key.id)
            fetch(similar)?.let { group(it,similar,Section.RECOMMENDED,"Álbuns a partir de $title") }
        }
        CatalogArea.ARTIST, CatalogArea.ALBUM -> {
            val section = if(area == CatalogArea.ARTIST) Section.ARTISTS else Section.ALBUMS
            group(page,query,section,"Correspondências para “$title”")
        }
        else -> Unit
    }
    return rooms
}
