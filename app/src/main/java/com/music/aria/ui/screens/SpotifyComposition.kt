package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.spotify.Entry
import com.music.aria.data.catalog.provider.spotify.Key
import com.music.aria.data.catalog.provider.spotify.Section
import kotlin.math.abs

internal enum class SpotifySlot(val label: String) {
    HOME("Início · Top 50 global"), EXPLORE("Explorar · seleções e paradas"),
    GENRE("Gêneros e subgêneros"), SEARCH("Busca confirmada"),
    ARTIST("Páginas de artistas"), ALBUM("Páginas de álbuns"),
    TRACK("Menu de faixas e créditos"), RECOMMENDATIONS("Início · sugestões pela faixa atual"),
    PODCASTS("Podcasts e episódios na busca"), ART("Capas nas seções do Spotify")
}

internal class SpotifyOptions(val active: Boolean, val disabled: Set<String>) {
    fun allows(slot: SpotifySlot) = active && slot.name !in disabled
    val art get() = allows(SpotifySlot.ART)
}

internal data class SpotifyRoom(val title: String, val entries: List<Entry>, val more: Query?)
internal fun spotifyTerm(title: String, artist: String) =
    listOf(title.trim(), artist.trim()).filter { it.isNotEmpty() }.joinToString(" ").take(200).trim()

internal suspend fun spotifyRooms(
    options: SpotifyOptions, area: CatalogArea, title: String, credit: String,
    duration: Long, signed: Boolean, load: suspend (Query) -> Page?
): List<SpotifyRoom> {
    if (!options.allows(SpotifySlot.valueOf(area.name))) return emptyList()
    val rooms = mutableListOf<SpotifyRoom>()
    val seen = mutableSetOf<Key>()
    fun add(label: String, entries: List<Entry>, query: Query?) {
        val visible = entries.filter { it.available != false && it.key !in seen }.distinctBy { it.key }.take(12)
        if (visible.isEmpty()) return
        seen.addAll(visible.map { it.key })
        rooms += SpotifyRoom(label,visible,query)
    }
    fun groups(page: Page, query: Query, sections: List<Section>) {
        for (section in sections) add(section.spotifyLabel(),page.groups[section].orEmpty(),query)
    }
    if (area == CatalogArea.HOME || area == CatalogArea.EXPLORE) {
        val pick = if (area == CatalogArea.HOME) chartPlaylists.entries.first() else chartPlaylists.entries.last()
        val query = Query.forKey(pick.value)
        val page = load(query)
        if (area == CatalogArea.EXPLORE) {
            add("Paradas e seleções",chartPlaylists.map { (name,key) ->
                if (key == pick.value) page?.subject ?: Entry(key,name) else Entry(key,name)
            },null)
        }
        if (page != null) add(pick.key,page.groups[Section.MEMBERS].orEmpty(),query)
        return rooms
    }
    if (title.isBlank()) return rooms
    if (area == CatalogArea.SEARCH) {
        val link = Key.parse(title)
        if (link != null) {
            if (link.kind.op == null || (!signed && link.kind == Kind.USER) ||
                (link.kind in setOf(Kind.SHOW,Kind.EPISODE) && !options.allows(SpotifySlot.PODCASTS))) return rooms
            val query = Query.forKey(link)
            val page = load(query) ?: return rooms
            add("Resultado do link", listOfNotNull(page.subject) + page.groups[Section.EPISODES].orEmpty(),query)
            return rooms
        }
    }
    if (!signed) return rooms
    if (area == CatalogArea.RECOMMENDATIONS && (credit.isBlank() || duration <= 0)) return rooms
    val term = spotifyTerm(title,if (area == CatalogArea.SEARCH) "" else credit)
    val query = Query(Operation.SEARCH,term)
    val page = load(query) ?: return rooms
    when (area) {
        CatalogArea.SEARCH -> {
            val sections = when (credit) {
                "SONGS" -> listOf(Section.TRACKS)
                "PLAYLISTS" -> listOf(Section.PLAYLISTS)
                "ARTISTS" -> listOf(Section.ARTISTS)
                "ALBUMS" -> listOf(Section.ALBUMS)
                "ALL" -> buildList {
                    add(Section.TRACKS); add(Section.ARTISTS); add(Section.ALBUMS); add(Section.PLAYLISTS)
                    if (options.allows(SpotifySlot.PODCASTS)) { add(Section.SHOWS); add(Section.EPISODES) }
                }
                else -> emptyList()
            }
            if (credit == "ALL") add("Resultados no Spotify", sections.flatMap { page.groups[it].orEmpty().take(2) },query)
            else groups(page,query,sections)
        }
        CatalogArea.GENRE -> add("Playlists para “$title”",page.groups[Section.PLAYLISTS].orEmpty(),query)
        CatalogArea.RECOMMENDATIONS -> {
            val match = page.groups[Section.TRACKS].orEmpty().distinctBy { it.key }.singleOrNull {
                it.title.equals(title,true) && it.credit.equals(credit,true) &&
                    it.durationMs != null && abs(it.durationMs - duration) <= 2000
            } ?: return rooms
            val similar = Query(Operation.SIMILAR_ALBUMS,match.key.id)
            add("A partir de $title",load(similar)?.groups?.get(Section.RECOMMENDED).orEmpty(),similar)
        }
        CatalogArea.ARTIST, CatalogArea.ALBUM -> {
            val artist = area == CatalogArea.ARTIST
            val candidates = page.groups[if (artist) Section.ARTISTS else Section.ALBUMS].orEmpty()
            val match = candidates.singleOrNull { it.title.equals(title,true) &&
                (artist || credit.isNotBlank() && it.credit.equals(credit,true)) }
            if (match == null) add("Resultados para “$title”",candidates,query)
            else {
                val details = Query.forKey(match.key)
                val info = load(details)
                add("Resultado para “$title”",listOf(info?.subject ?: match),details)
                if (info != null) groups(info,details,if (artist) listOf(Section.PICK,Section.LATEST,
                    Section.TOP,Section.POPULAR,Section.ALBUMS,Section.SINGLES,Section.COMPILATIONS,
                    Section.APPEARS,Section.CURATED,Section.FEATURING,Section.DISCOVERED,Section.RELATED,
                    Section.EVENTS) else listOf(Section.EDITIONS,Section.MORE_ALBUMS,Section.ARTISTS))
            }
        }
        else -> Unit
    }
    return rooms
}
