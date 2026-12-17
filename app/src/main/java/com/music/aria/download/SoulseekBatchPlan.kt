package com.music.aria.download

import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.acquisition.a0.A0ProviderEditionProof
import com.music.aria.acquisition.a0.A0AppleMusicSourceEditionProof

/**
 * One album/EP/single release request becomes an ordered list of separate
 * manual authorizations. There is no automatic selection, implicit retry,
 * parallel P/F session or filename-based identity assumption.
 */
internal object SoulseekBatchPlan {
    const val MAX_TRACKS = 64

    /**
     * These namespaces identify canonical metadata or a native catalog
     * resource. None may be silently weakened into an artist/title query.
     * This is a refusal boundary, NOT an assertion that a key is well formed
     * or a source has already established a crosswalk.
     * Bare UUIDs and unrelated opaque playback keys are not identity proof.
     */
    fun requiresCanonicalPreparation(value:String?):Boolean {
        val key=value?.trim() ?:return false
        return listOf("musicbrainz:", "catalog:", "itunes:", "apple_music_web:",
            "discogs:", "bitchord://canonical", "aria://canonical")
            .any { key.startsWith(it,ignoreCase=true) }
    }

    /**
     * Pure, read-only join between canonical release slots and peer-offer
     * observations. A peer's folder is not proof of a release or an album
     * download. This never starts a transfer or changes the manual batch.
     */
    fun previewDiscovery(
        entries:List<Entry>,
        offers:List<com.music.aria.acquisition.a0.A0ReleaseDiscoveryPlanner.Offer>,
        evidence:com.music.aria.acquisition.a0.A0PeerReliabilityEvidence=
            com.music.aria.acquisition.a0.A0PeerReliabilityEvidence(),
    ):com.music.aria.acquisition.a0.A0ReleaseDiscoveryPlanner.Preview {
        require(entries.size in 1..MAX_TRACKS)
        return com.music.aria.acquisition.a0.A0ReleaseDiscoveryPlanner.preview(
            entries.map { entry ->
                com.music.aria.acquisition.a0.A0ReleaseDiscoveryPlanner.Target(
                    id=entry.trackId,expectedDurationSeconds=entry.durationSeconds)
            },offers,evidence)
    }

    /** A user may vary the network search, but never the release slot's
     * original artist/title identity or its album/version preflight.
     */
    fun identityQuery(entry:Entry?,editedSearch:String):String =
        entry?.query ?: editedSearch

    /**
     * On a release batch, never read the duration of a different slot from
     * the Activity Intent. Missing per-track duration must stay unknown.
     */
    fun expectedDuration(entry:Entry?,singleDuration:Int?):Int? =
        if(entry!=null)entry.durationSeconds?.takeIf { it in 15..7200 }
        else singleDuration?.takeIf { it in 15..7200 }

    data class SourceTrack(
        val trackId: String,
        val artist: String,
        val title: String,
        val creditedArtists: List<String>,
        val album: String?,
        val durationSeconds: Int?,
    )

    /** Source-scoped exact edition, with no implied MusicBrainz crosswalk. */
    data class NativeSlot(val edition:A0AppleMusicSourceEditionProof.Edition,
        val slot:A0AppleMusicSourceEditionProof.Slot,
        val quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot) {
        fun target()=A3AcquisitionLedger.NativeTarget(edition.key,slot.key,slot.disc,slot.track)
        fun query()=SoulseekDownloadRouting.automaticQuery(slot.artist,slot.title,true)
        fun duration()=((slot.durationMs+500L)/1000L).toInt().takeIf { it in 15..7200 }
        fun matches(entry:Entry)=edition.slots.count { it==slot }==1 && slot.albumKey==edition.key &&
            entry.trackId==slot.key && entry.query==query() && entry.album==edition.albumTitle &&
            duration()!=null && entry.durationSeconds==duration() && runCatching { target() }.isSuccess
    }

    data class Entry(
        val trackId: String,
        val query: String,
        val album: String?,
        val durationSeconds: Int?,
        val prepared: A0MusicBrainzAcquisitionCatalogReader.PreparedTrack? = null,
        /** Catalog-only provenance; must not be treated as identity of downloaded bytes. */
        val sourceIdentity: A0ProviderEditionProof.CatalogSlotIdentity? = null,
        val nativeSlot: NativeSlot? = null,
        /** A fresh direct MB release proof, admitted only with its original route ticket. */
        val directMusicBrainzSource:Boolean=false,
    ) {
        /** A queue slot and a recording are different identities. Legacy
         * requests retain their original conservative source-ID fence. */
        val recordingIdentity: String get() = prepared?.intent?.ids?.recordingMbid
            ?.let { "musicbrainz:recording:${it.lowercase(java.util.Locale.ROOT)}" } ?: trackId

        fun canonicalMetadataMatches(): Boolean {
            nativeSlot?.let { return !directMusicBrainzSource && prepared==null && sourceIdentity==null && it.matches(this) }
            if(directMusicBrainzSource && (prepared?.scope!=A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION ||
                sourceIdentity!=null || prepared.intent.ids?.releaseMbid==null))return false
            val catalog=prepared ?: return sourceIdentity==null && !requiresCanonicalPreparation(trackId)
            if(sourceIdentity?.matches(catalog)==false)return false
            val intent=catalog.intent
            return intent.origin==A0CanonicalAcquisitionIntent.Origin.CANONICAL_CATALOG &&
                intent.ids?.recordingMbid!=null && intent.ids.releaseMbid!=null &&
                catalog.scopeMatchesIntent && trackId==catalog.trackMbid &&
                query==catalog.query && album==intent.requestedAlbum &&
                !album.isNullOrBlank() && durationSeconds==intent.expectedDurationSeconds
        }

        /** Build the exact A3 identity record shared by automatic and manual paths. */
        fun toA3AutomaticSlot(
            id:String,
            quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot?=null,
        ):A3AcquisitionLedger.AutomaticSlot {
            val catalog=prepared
            val canonicalTarget=catalog?.let { track ->
                require(canonicalMetadataMatches()) {
                    "Cannot reserve a non-canonical prepared queue slot"
                }
                val ids=checkNotNull(track.intent.ids)
                A3AcquisitionLedger.CanonicalTarget(
                    recordingMbid=checkNotNull(ids.recordingMbid),
                    releaseMbid=checkNotNull(ids.releaseMbid),
                    trackMbid=track.trackMbid,
                    groupMbid=checkNotNull(ids.releaseGroupMbid),
                    strictExactRelease=track.intent.strictExactRelease,
                )
            }
            return A3AcquisitionLedger.AutomaticSlot(
                id=id,
                recordingId=recordingIdentity,
                query=query,
                album=album,
                compatibilityRecordingIds=catalog?.compatibilityRecordingIds.orEmpty(),
                canonicalTarget=canonicalTarget,
                nativeTarget=nativeSlot?.also { require(canonicalMetadataMatches()) }?.target(),
                qualityProfileKey=quality?.let(::qualityProfileKey),
            )
        }

        private fun qualityProfileKey(
            profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        ):String = listOf(
            profile.preset.name,
            profile.strict.toString(),
            profile.allowedCodecs.map { it.name }.sorted().joinToString(","),
            profile.minBitrateKbps?.toString().orEmpty(),
            profile.minSampleRateHz?.toString().orEmpty(),
            profile.minBitDepth?.toString().orEmpty(),
        ).joinToString("|")

        fun matchesQuality(profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot):Boolean {
            val requested=nativeSlot?.quality ?: prepared?.intent?.quality ?: return true
            return requested.preset==profile.preset && requested.strict==profile.strict &&
                requested.allowedCodecs==profile.allowedCodecs &&
                requested.minBitrateKbps==profile.minBitrateKbps &&
                requested.minSampleRateHz==profile.minSampleRateHz &&
                requested.minBitDepth==profile.minBitDepth
        }
    }

    fun fromNativeEdition(edition:A0AppleMusicSourceEditionProof.Edition,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot):List<Entry>? {
        val entries=edition.slots.map { slot ->
            val native=NativeSlot(edition,slot,quality)
            Entry(slot.key,native.query() ?:return null,edition.albumTitle,native.duration() ?:return null,
                nativeSlot=native).takeIf { it.canonicalMetadataMatches() } ?:return null
        }
        return entries.takeIf { scopesMatchBatch(it) }
    }

    /** Preparation is not a download authorization; the caller must still
     * submit through the existing explicit queue and its admission gates. */
    fun fromPrepared(track:A0MusicBrainzAcquisitionCatalogReader.PreparedTrack):Entry? =
        Entry(track.trackMbid,track.query,track.intent.requestedAlbum,
            track.intent.expectedDurationSeconds,track).takeIf { it.canonicalMetadataMatches() }

    /**
     * A canonical batch cannot contain legacy filler, mix editions, reorder
     * positions or reinterpret a recording-only request as an album.
     * This verifies the shape of a batch, NOT completeness of the edition.
     */
    fun scopesMatchBatch(entries:List<Entry>):Boolean {
        if(entries.any { it.nativeSlot!=null }) {
            val first=entries.firstOrNull()?.nativeSlot ?:return false
            return entries.size in 1..MAX_TRACKS && entries.all { it.canonicalMetadataMatches() &&
                it.nativeSlot?.edition==first.edition } &&
                entries.map { it.nativeSlot?.slot }==first.edition.slots
        }
        if(entries.size<=1)return true
        if(entries.any { it.directMusicBrainzSource } && entries.any { !it.directMusicBrainzSource })return false
        val prepared=entries.mapNotNull { it.prepared }
        if(prepared.isEmpty())return true
        if(prepared.size!=entries.size || prepared.any {
                !it.scopeMatchesIntent ||
                    it.scope!=A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION
            })return false
        val release=prepared.first().intent.ids?.releaseMbid ?:return false
        val group=prepared.first().intent.ids?.releaseGroupMbid ?:return false
        var previousDisc=0
        var previousTrack=0
        for(track in prepared) {
            if(track.intent.ids?.releaseMbid!=release ||
                track.intent.ids?.releaseGroupMbid!=group)return false
            val disc=track.mediumNumber ?:return false
            val position=track.trackNumber ?:return false
            if(disc<=0 || position<=0 || disc<previousDisc ||
                (disc==previousDisc && position<=previousTrack))return false
            previousDisc=disc
            previousTrack=position
        }
        return true
    }

    fun prepare(
        tracks: List<SourceTrack>,
        releaseTitle: String?,
        isRelease: Boolean,
        pilotAvailable: Boolean,
        automatic:Boolean=false,
        providerAuthorized:Boolean = if(automatic) false else
            com.music.aria.acquisition.a0.SoulseekActiveSession.bindDownloadPermission(
                com.music.aria.data.providers.ProviderRuntime.gateOrNull(),
            ),
    ): List<Entry>? {
        if(!isRelease || !pilotAvailable || tracks.size !in 2..MAX_TRACKS) return null
        val entries=tracks.map { song ->
            if(song.trackId.isBlank() || song.trackId.length>180 ||
                requiresCanonicalPreparation(song.trackId)) return null
            val query=if(automatic) SoulseekDownloadRouting.automaticQuery(
                artist=song.artist,title=song.title,pilotAvailable=true,
                creditedArtists=song.creditedArtists,
            ) ?: return null else {
                val routed=SoulseekDownloadRouting.route(
                    artist=song.artist,title=song.title,count=1,
                    pilotAvailable=true,creditedArtists=song.creditedArtists,
                    providerAuthorized=providerAuthorized,
                )
                if(routed !is SoulseekDownloadRouting.Decision.ManualSearch) return null
                routed.query
            }
            val album=if(automatic) SoulseekDownloadRouting.automaticAlbumHint(
                songAlbum=song.album,playingAlbum=null,targetAlbum=releaseTitle,
                samePlayingTrack=false,fromAlbum=true,
            ) else SoulseekDownloadRouting.albumHint(
                songAlbum=song.album,playingAlbum=null,targetAlbum=releaseTitle,
                samePlayingTrack=false,fromAlbum=true,
            )
            Entry(
                trackId=song.trackId,
                query=query,
                album=album,
                durationSeconds=song.durationSeconds?.takeIf{it in 15..7200},
            )
        }
        return entries
    }
}

/** In-memory, per-Activity batch state. Each saved item gets its own ledger
 * record from the existing acquisition pipeline. Nothing is marked saved until
 * MediaStore/SAF publication succeeds; skipping never deletes an existing file.
 */
internal class SoulseekBatchSession(val entries: List<SoulseekBatchPlan.Entry>) {
    init { require(entries.size in 2..SoulseekBatchPlan.MAX_TRACKS) }
    var index:Int=0
        private set
    // Never count a navigation-only selection as a manual skip. A bulk
    // recovery can jump between 23 pending slots without losing any of them.
    private val savedIndices=HashSet<Int>()
    private val skippedIndices=HashSet<Int>()
    val succeeded:Int get()=savedIndices.size
    val skipped:Int get()=skippedIndices.size

    val pendingIndices:List<Int>
        get()=entries.indices.filter { it !in savedIndices && it !in skippedIndices }
    val current:SoulseekBatchPlan.Entry?
        get()=entries.getOrNull(index)
    val isComplete:Boolean
        get()=savedIndices.size+skippedIndices.size==entries.size
    val currentSaved:Boolean get()=index in savedIndices

    /** Explicit navigation only; never authorizes P/F or changes A3 state. */
    fun selectPending(targetIndex:Int):Boolean {
        if(isComplete || targetIndex !in entries.indices ||
            targetIndex in savedIndices || targetIndex in skippedIndices)
            return false
        index=targetIndex
        return true
    }

    fun markSaved():Boolean {
        if(isComplete || index !in entries.indices ||
            currentSaved || index in skippedIndices)return false
        return savedIndices.add(index)
    }

    /** A user-confirmed skip, not an implicit consequence of selection. */
    fun advance():Boolean {
        if(isComplete || index !in entries.indices)return false
        if(!currentSaved)skippedIndices.add(index)
        val next=(1..entries.size).asSequence()
            .map { (index+it)%entries.size }
            .firstOrNull { it !in savedIndices && it !in skippedIndices }
        index=next ?: entries.size
        return next!=null
    }
}
