package com.music.aria.data.catalog.provider.applemusicweb

import java.text.Normalizer
import java.util.Locale

@kotlinx.serialization.Serializable
internal data class AppleMusicWebRoomRef(
    val storefront: String, val genreId: String?, val id: String, val title: String,
    val curatorId: String? = null,
)
internal data class AppleMusicWebRoomPage(
    val room: AppleMusicWebRoomRef, val kind: AppleMusicWebKind,
    val items: List<AppleMusicWebItem>, val sourceRows: Int, val excludedRows: Int,
    val unresolvedReferences: Int, val nextCursor: String?,
)

/** Localized semantic aliases observed by the Python oracle. No guessed room ID. */
internal enum class AppleMusicWebHomeShelf(val labels: Set<String>, val kind: AppleMusicWebKind) {
    NEW_THIS_WEEK(setOf("New This Week", "Novidades da semana", "Nouveautés de la semaine"), AppleMusicWebKind.ALBUM),
    RECENT_RELEASES(setOf("Recent Releases", "Lançamentos recentes", "Sorties récentes"), AppleMusicWebKind.ALBUM),
    TRENDING_SONGS(setOf("Trending Songs", "Músicas em alta", "Titres tendances"), AppleMusicWebKind.SONG),
    BEST_NEW_SONGS(setOf("Best New Songs", "Melhores músicas novas", "Titres du moment"), AppleMusicWebKind.SONG),
    UPDATED_PLAYLISTS(setOf("Updated Playlists", "Playlists atualizadas"), AppleMusicWebKind.PLAYLIST),
    CITY_CHARTS(setOf("City Charts", "As mais tocadas por cidade"), AppleMusicWebKind.PLAYLIST),
    ON_TOUR(setOf("On Tour", "Agora em turnê"), AppleMusicWebKind.PLAYLIST),
    COMING_SOON(setOf("Coming Soon", "Em breve"), AppleMusicWebKind.ALBUM),
    DJ_MIXES(setOf("Latest DJ Mixes","New DJ Mixes","DJ mixes mais recentes"),AppleMusicWebKind.ALBUM),
    RADIO_LIVE(setOf("Listen to Live Radio Now","Listen to Live Radio","Ouça rádio ao vivo agora"),AppleMusicWebKind.STATION),
    RADIO_CATALOG(setOf("New Radio Episodes","Novos episódios de rádio"),AppleMusicWebKind.STATION),
    SEASON_SUMMER(setOf("Summer Sounds","Sons do verão"),AppleMusicWebKind.PLAYLIST),
    YEAR_REVIEW(emptySet(),AppleMusicWebKind.PLAYLIST),
}

private fun homeFold(value:String):String = Normalizer.normalize(value,Normalizer.Form.NFKD)
    .replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()

/** The exact observed year-specific playlist room, not a generic chart.
 * A previous-year retrospective may stay active in the new year's opening. */
internal fun appleMusicWebHomeReviewYear(title:String,nowYear:Int=java.time.LocalDate.now().year):Int? =
    Regex("(?:as musicas mais ouvidas de|most played songs of|most listened to songs of) ([0-9]{4})")
        .matchEntire(homeFold(title))?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it in nowYear-1..nowYear}

internal fun resolveAppleMusicWebHomeRoom(
    rooms: List<AppleMusicWebRoomRef>, storefront: String, shelf: AppleMusicWebHomeShelf,
): AppleMusicWebRoomRef? {
    val keys=shelf.labels.map(::homeFold).toSet()
    return rooms.filter { it.storefront == storefront && it.genreId == null && it.curatorId == null &&
        (if(shelf==AppleMusicWebHomeShelf.YEAR_REVIEW)appleMusicWebHomeReviewYear(it.title)!=null else homeFold(it.title) in keys) }
        .distinctBy { it.id }.singleOrNull()
}
