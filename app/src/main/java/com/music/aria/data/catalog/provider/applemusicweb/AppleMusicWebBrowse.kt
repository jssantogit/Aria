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
}

internal fun resolveAppleMusicWebHomeRoom(
    rooms: List<AppleMusicWebRoomRef>, storefront: String, shelf: AppleMusicWebHomeShelf,
): AppleMusicWebRoomRef? {
    fun fold(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    val keys = shelf.labels.map(::fold).toSet()
    return rooms.filter { it.storefront == storefront && it.genreId == null && it.curatorId == null && fold(it.title) in keys }
        .distinctBy { it.id }.singleOrNull()
}
