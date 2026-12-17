package com.music.aria.download

import com.music.aria.data.model.Song
import com.music.aria.acquisition.a0.A0SearchQuery

/** Use only the user-requested labels for an unclassified legacy request.
 * Never assign MusicBrainz/Apple IDs or infer an album from the peer path.
 */
internal object A4UnresolvedStoragePlan {
    fun from(entry:SoulseekBatchPlan.Entry,song:Song?,extension:String):A4CatalogStorageLayout.Plan {
        require(entry.prepared==null && entry.canonicalMetadataMatches())
        require(A0SearchQuery.canonicalArtistTitle(entry.query)!=null)
        val parts=entry.query.split(Regex("\\s+[-–—]\\s+"),limit=2)
        val supplied=song?.takeIf { it.videoId==entry.trackId }
        val artist=supplied?.artist?.takeIf(String::isNotBlank) ?:parts[0]
        val title=supplied?.title?.takeIf(String::isNotBlank) ?:parts[1]
        val album=entry.album?.takeIf(String::isNotBlank)
        val release=A4CatalogStorageLayout.Release(null,null,artist,null,
            album ?: "Faixas avulsas",false)
        // No independently verified edition/slot, so no invented number.
        return A4CatalogStorageLayout.plan(release,title,null,null,extension)
    }
}
