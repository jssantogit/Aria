package com.music.aria.download

import com.music.aria.acquisition.a0.A0SearchQuery
import com.music.aria.acquisition.a0.A0NativeEditionPreparation
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader

/**
 * Admission is deliberately independent from the candidate ranking: neither
 * a download tap nor an enabled preference alone grants unattended execution.
 * This is checked before entering the service queue; the engine checks again
 * immediately before opening any Soulseek socket.
 */
internal object SoulseekAutoQueueAdmission {
    /** Only typed refusal codes may enter telemetry; no queries or source IDs. */
    enum class Refusal {
        REQUEST_NOT_EXPLICIT, OPT_IN_REQUIRED, PILOT_UNAVAILABLE,
        NETWORK_RESTRICTED, BATCH_SIZE_INVALID, DUPLICATE_TRACK_IDS,
        INVALID_TRACK_METADATA,
    }

    /**
     * Song metadata is a display/publication hint, not a crosswalk. Only an
     * exact legacy slot may carry one. Canonical requests use the prepared
     * identity and never an unrelated provider Song. An empty hint list is
     * valid; missing hints are not substituted from another slot.
     */
    fun allowsSourceSongs(
        entries:List<SoulseekBatchPlan.Entry>,
        sourceSongs:List<com.music.aria.data.model.Song>,
    ):Boolean {
        if(sourceSongs.isEmpty())return true
        if(entries.any { it.prepared!=null || it.nativeSlot!=null } ||
            sourceSongs.size>entries.size ||
            sourceSongs.map { it.videoId }.distinct().size!=sourceSongs.size)return false
        val ids=entries.mapTo(HashSet()) { it.trackId }
        return sourceSongs.all { song ->
            song.videoId in ids &&
                !SoulseekBatchPlan.requiresCanonicalPreparation(song.videoId) &&
                !SoulseekBatchPlan.requiresCanonicalPreparation(song.albumId) &&
                !SoulseekBatchPlan.requiresCanonicalPreparation(song.localUri)
        }
    }

    /**
     * A native edition's UI route is valid only at the explicit bridge's
     * captured account generation and with exact prepared edition slots.
     * This is a defensive shape check, not a substitute for the source proof.
     * A legacy or MusicBrainz-only request has no native route to claim.
     */
    fun allowsNativeEditionRoute(
        sourceBrowseId:String?,
        expectedDownloadGeneration:Long?,
        entries:List<SoulseekBatchPlan.Entry>,
    ):Boolean {
        if(sourceBrowseId==null)return entries.none { it.nativeSlot!=null || it.directMusicBrainzSource }
        val route=A0NativeEditionPreparation.parse(sourceBrowseId) ?:return false
        if(expectedDownloadGeneration==null || entries.isEmpty())return false
        if(route is A0NativeEditionPreparation.Target.MusicBrainz) return entries.all { entry ->
            val prepared=entry.prepared
            prepared!=null && entry.directMusicBrainzSource && entry.nativeSlot==null && entry.sourceIdentity==null &&
                prepared.scope==A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION &&
                prepared.intent.ids?.releaseMbid==route.releaseMbid && entry.canonicalMetadataMatches()
        } && SoulseekBatchPlan.scopesMatchBatch(entries)
        if(entries.any { it.directMusicBrainzSource })return false
        if(entries.any { it.nativeSlot!=null })return entries.all {
            it.nativeSlot?.edition?.key==sourceBrowseId && it.canonicalMetadataMatches()
        } && SoulseekBatchPlan.scopesMatchBatch(entries)
        return entries.all { entry ->
            val prepared=entry.prepared
            prepared!=null &&
                prepared.scope==A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION &&
                prepared.scopeMatchesIntent &&
                entry.canonicalMetadataMatches()
        } && SoulseekBatchPlan.scopesMatchBatch(entries)
    }

    fun refusal(
        entries:List<SoulseekBatchPlan.Entry>,
        userRequested:Boolean,
        optedIn:Boolean,
        devPilot:Boolean,
        downloadsAllowed:Boolean,
    ):Refusal? {
        if(!userRequested)return Refusal.REQUEST_NOT_EXPLICIT
        if(!optedIn)return Refusal.OPT_IN_REQUIRED
        if(!devPilot)return Refusal.PILOT_UNAVAILABLE
        if(!downloadsAllowed)return Refusal.NETWORK_RESTRICTED
        if(entries.size !in 1..SoulseekBatchPlan.MAX_TRACKS)
            return Refusal.BATCH_SIZE_INVALID
        if(entries.map { it.trackId }.distinct().size!=entries.size ||
            entries.map { it.recordingIdentity }.distinct().size!=entries.size)
            return Refusal.DUPLICATE_TRACK_IDS
        if(!SoulseekBatchPlan.scopesMatchBatch(entries))return Refusal.INVALID_TRACK_METADATA
        if(!entries.all { entry ->
                entry.canonicalMetadataMatches() && entry.trackId.isNotBlank() && entry.trackId.length<=180 &&
                    !entry.trackId.any(Char::isISOControl) &&
                    entry.query.isNotBlank() && entry.query.length<=120 &&
                    !SoulseekDownloadRouting.unsafeIdentity(entry.query) &&
                    (entry.album==null || (entry.album.length<=120 &&
                        entry.album.isNotBlank() &&
                        !SoulseekDownloadRouting.unsafeIdentity(entry.album))) &&
                    (entry.durationSeconds==null ||
                        entry.durationSeconds in 15..7200) &&
                    A0SearchQuery.canonicalArtistTitle(entry.query)!=null
            })return Refusal.INVALID_TRACK_METADATA
        return null
    }

    fun allows(
        entries:List<SoulseekBatchPlan.Entry>,
        userRequested:Boolean,
        optedIn:Boolean,
        devPilot:Boolean,
        downloadsAllowed:Boolean,
    ):Boolean = refusal(entries,userRequested,optedIn,devPilot,downloadsAllowed)==null
}
