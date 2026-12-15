package com.music.aria.ui.screens

import android.content.Context
import com.music.aria.data.LocalGroups
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.Song
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Release chronology must follow the exact local edition when one exists.
 * Legacy title-only groups retain the earlier verified-date fallback only
 * when the matching shelf and release are unambiguous. */
internal suspend fun mostRecentVerifiedLocalArtistAlbum(
    context: Context,
    songs: List<Song>,
    shelves: List<HomeShelf>,
): ShelfItem? = withContext(Dispatchers.IO) {
    val cards = shelves.flatMap(HomeShelf::items).distinctBy { it.browseId }
    if (cards.isEmpty()) return@withContext null
    val dao = CanonicalCatalogDatabase.get(context.applicationContext).catalogDao()
    val today = LocalDate.now(ZoneOffset.UTC)
    fun day(raw: String?): LocalDate? = raw?.takeIf {
        it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
    }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { !it.isAfter(today) }

    data class Candidate(val day: LocalDate, val card: ShelfItem, val type: String)
    val candidates = mutableListOf<Candidate>()
    val exactCards = cards.mapNotNull { card ->
        val edition = LocalGroups.editionIdOf(card.browseId) ?: return@mapNotNull null
        val folder = LocalGroups.folderOf(card.browseId) ?: return@mapNotNull null
        if (songs.none { LocalGroups.albumPageId(folder, it) == card.browseId }) return@mapNotNull null
        val localId = dao.entityIdForExternalIdentity("local-tags", "release", "acquired-edition:" + edition)
            ?: return@mapNotNull null
        localId to card
    }
    val proofs = exactCards.map { it.first }.distinct().chunked(300)
        .flatMap { dao.acquiredArtistReleaseEvidence(it) }.associateBy { it.releaseId }
    for ((id, card) in exactCards) {
        val proof = proofs[id] ?: continue
        val date = day(proof.firstReleaseDate) ?: continue
        val label = when (proof.primaryType) {
            "Album" -> "Álbum"
            "EP" -> "EP"
            "Single" -> "Single"
            else -> continue
        }
        candidates.add(Candidate(date, card, label))
    }

    // An exact-edition card never falls through to another release with its
    // name. Even an undated exact edition stays undated rather than borrowing.
    val legacyCards = cards.filter { LocalGroups.editionIdOf(it.browseId) == null }
        .groupBy { it.title.trim().lowercase(Locale.ROOT) }
        .mapNotNull { (title, matches) -> matches.singleOrNull()?.let { title to it } }.toMap()
    val legacySongs = songs.filter { song ->
        val title = song.albumName?.trim()?.lowercase(Locale.ROOT) ?: return@filter false
        val card = legacyCards[title] ?: return@filter false
        val folder = LocalGroups.folderOf(card.browseId) ?: return@filter false
        LocalGroups.albumPageId(folder, song) == card.browseId
    }
    val songByUri = legacySongs.mapNotNull { song -> song.localUri?.let { it to song } }.toMap()
    val assets = songByUri.keys.toList().chunked(300).flatMap {
        dao.localAssetsBySourceKeys(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER, it)
    }
    val titleByRecording = assets.mapNotNull { asset ->
        songByUri[asset.sourceKey]?.albumName?.trim()?.lowercase(Locale.ROOT)
            ?.let { asset.recordingId to it }
    }.groupBy({ it.first }, { it.second }).mapNotNull { (id, titles) ->
        titles.distinct().singleOrNull()?.let { id to it }
    }.toMap()
    val ids = titleByRecording.keys.toList()
    val titles = ids.chunked(300).flatMap { dao.recordingReleaseTitlesByIds(it) }
        .associateBy { it.recordingId to it.releaseId }
    val dates = ids.chunked(300).flatMap { dao.recordingReleaseDatesByIds(it) }
    val legacyProofs = dates.mapNotNull { row ->
        val title = titleByRecording[row.recordingId] ?: return@mapNotNull null
        val linked = titles[row.recordingId to row.releaseId]?.releaseTitle
            ?.trim()?.lowercase(Locale.ROOT)
        if (linked != title) return@mapNotNull null
        Triple(title, row.releaseId, day(row.releaseDate))
    }.groupBy { it.first }
    for ((title, matches) in legacyProofs) {
        if (matches.map { it.second }.distinct().size != 1) continue
        val date = matches.map { it.third }.distinct().singleOrNull() ?: continue
        val card = legacyCards[title] ?: continue
        candidates.add(Candidate(date, card, "Álbum"))
    }
    val newest = candidates.maxWithOrNull(compareBy<Candidate> { it.day }.thenBy { it.card.browseId.orEmpty() })
        ?: return@withContext null
    newest.card.copy(subtitle = newest.type + " · " + newest.day.year)
}
