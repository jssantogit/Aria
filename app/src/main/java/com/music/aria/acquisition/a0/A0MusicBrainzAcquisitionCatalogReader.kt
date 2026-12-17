package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.CanonicalCatalogDao
import com.music.aria.download.SoulseekDownloadRouting
import java.util.Locale

/** Local MusicBrainz graph only. No provider requests, writes or peer data.
 * A cache miss is not proof of a conflicting catalogue relationship.
 * The graph has no complete exclusive release-label inventory; never
 * manufacture alias evidence from a release title or release group.
 */
internal class A0MusicBrainzAcquisitionCatalogReader(
    private val dao:CanonicalCatalogDao,
) {
    suspend fun lookup(ids:A0CanonicalAcquisitionIntent.CanonicalIds):
        A0CanonicalAcquisitionResolver.Lookup {
        val release=ids.releaseMbid?.lowercase(Locale.ROOT)
            ?:return A0CanonicalAcquisitionResolver.Lookup.Missing
        val recording=ids.recordingMbid?.lowercase(Locale.ROOT)
        val rows=dao.acquisitionReleaseEvidence(release,recording.orEmpty())
        if(rows.isEmpty())return A0CanonicalAcquisitionResolver.Lookup.Missing
        if(rows.size!=1 || rows.any { it.ambiguousRelease || it.ambiguousRecording || it.ambiguousGroup })
            return A0CanonicalAcquisitionResolver.Lookup.Ambiguous
        val evidence=rows.single()
        return A0CanonicalAcquisitionResolver.Lookup.Found(
            A0CanonicalAcquisitionResolver.CatalogFacts(
                releaseMbid=release,
                releaseGroupMbid=evidence.groupMbid,
                recordingMbidsOnRelease=if(recording!=null && evidence.recordingLinked)
                    setOf(recording) else emptySet(),
                uniqueReleaseLabels=emptySet(),
            )
        )
    }

    /** A read-only target for the existing explicit download entry point.
     * The actual UI row and its edition context must supply all three MBIDs.
     * Display titles (including track-position prefixes) are not used.
     */
    enum class Scope { EXACT_EDITION, RECORDING_IN_RELEASE_CONTEXT }

    class PreparedTrack internal constructor(
        val trackMbid:String,
        val query:String,
        val intent:A0CanonicalAcquisitionIntent,
        internal val catalogRecordingId:String?=null,
        val scope:Scope=Scope.EXACT_EDITION,
        val requiresUniqueRecordingSlot:Boolean=false,
        internal val mediumNumber:Int?=null,
        internal val trackNumber:Int?=null,
    ) {
        val scopeMatchesIntent:Boolean get()=intent.strictExactRelease==(scope==Scope.EXACT_EDITION)
        /** Conservative duplicate fences only: never proof of a peer file. */
        val compatibilityRecordingIds:List<String> get() = listOfNotNull(
            trackMbid,intent.ids?.recordingMbid,catalogRecordingId
        ).filter { it.isNotBlank() && it.length<=180 && !it.any(Char::isISOControl) }
            .map { it.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ") }.distinct()
        val authorizesTransfer:Boolean get()=false

        /** One comparison contract for menu confirmation and worker preflight.
         * Positions and the internal owner are part of the snapshot, not
         * optional display fields. An incomplete old snapshot cannot silently
         * become a different edition/slot on revalidation.
         */
        internal fun matchesFresh(other:PreparedTrack):Boolean {
            val a=intent
            val b=other.intent
            val aq=a.quality
            val bq=b.quality
            return scopeMatchesIntent && other.scopeMatchesIntent &&
                scope==other.scope && requiresUniqueRecordingSlot==other.requiresUniqueRecordingSlot &&
                trackMbid==other.trackMbid && query==other.query &&
                catalogRecordingId!=null && catalogRecordingId==other.catalogRecordingId &&
                mediumNumber!=null && mediumNumber==other.mediumNumber &&
                trackNumber!=null && trackNumber==other.trackNumber &&
                a.origin==A0CanonicalAcquisitionIntent.Origin.CANONICAL_CATALOG &&
                a.origin==b.origin &&
                a.ids?.recordingMbid!=null && a.ids.recordingMbid==b.ids?.recordingMbid &&
                a.ids.releaseMbid!=null && a.ids.releaseMbid==b.ids?.releaseMbid &&
                a.ids.releaseGroupMbid!=null && a.ids.releaseGroupMbid==b.ids?.releaseGroupMbid &&
                a.title==b.title && a.artistCredits==b.artistCredits &&
                a.requestedAlbum==b.requestedAlbum && a.requestedVersion==b.requestedVersion &&
                a.expectedDurationSeconds==b.expectedDurationSeconds &&
                a.strictExactRelease==b.strictExactRelease &&
                compatibilityRecordingIds==other.compatibilityRecordingIds &&
                aq.preset==bq.preset && aq.strict==bq.strict &&
                aq.allowedCodecs==bq.allowedCodecs && aq.minBitrateKbps==bq.minBitrateKbps &&
                aq.minSampleRateHz==bq.minSampleRateHz && aq.minBitDepth==bq.minBitDepth
        }

        override fun toString()="PreparedCatalogTrack(redacted)"
    }

    suspend fun prepareTrack(
        releaseMbid:String,recordingMbid:String,trackMbid:String,
        expectedGroupMbid:String?=null,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? = prepare(releaseMbid,recordingMbid,trackMbid,expectedGroupMbid,quality,Scope.EXACT_EDITION)

    /** Explicit single-recording request, anchored to a verified release slot.
     * Album, duration and version constraints remain; a peer's metadata can
     * support a provisional match, not an authenticated master or edition.
     * Never called as a fallback from an unsuccessful exact-edition request. */
    suspend fun prepareRecordingFromTrack(
        releaseMbid:String,recordingMbid:String,trackMbid:String,
        expectedGroupMbid:String?=null,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? = prepare(releaseMbid,recordingMbid,trackMbid,expectedGroupMbid,quality,
        Scope.RECORDING_IN_RELEASE_CONTEXT)

    /** A row on a release page already holds an exact Track MBID. Resolve its
     * persisted release context, not the first recording match in the cache.
     * An invalid/stale explicit slot must never fall back to a different slot. */
    suspend fun prepareRecordingFromSlot(recordingMbid:String,trackMbid:String,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        val track=dao.catalogMusicBrainzTrack(trackMbid.lowercase(Locale.ROOT)) ?:return null
        val release=dao.musicBrainzReleaseEnrichment(track.releaseId)?.mbid ?:return null
        return prepareRecordingFromTrack(release,recordingMbid,trackMbid,quality=quality)
            ?.takeIf { it.intent.expectedDurationSeconds!=null }
    }

    /** Only for a metadata-only recording row with no explicit edition context.
     * Never fetch or pick an arbitrary edition; absent or multiple cached slots
     * are unavailable. The selected slot still passes the full relationship check. */
    suspend fun prepareUniqueRecording(recordingMbid:String,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        val recording=recordingMbid.lowercase(Locale.ROOT)
        val slot=dao.acquisitionRecordingSlots(recording).singleOrNull() ?:return null
        val target=prepareRecordingFromTrack(slot.releaseMbid,recording,slot.trackMbid,quality=quality)
            ?:return null
        if(target.intent.expectedDurationSeconds==null)return null
        // Recheck uniqueness after the relational read; the worker repeats the
        // exact slot checks before opening any network connection.
        if(dao.acquisitionRecordingSlots(recording).singleOrNull()!=slot)return null
        return PreparedTrack(target.trackMbid,target.query,target.intent,
            target.catalogRecordingId,target.scope,requiresUniqueRecordingSlot=true,
            mediumNumber=target.mediumNumber,trackNumber=target.trackNumber)
    }

    /**
     * Read-only bridge for an already identified canonical Recording entity.
     * Do not pass a provider-native track key, title or arbitrary Song.videoId
     * as a Recording ID. No lookup by title, no new external identity claim,
     * no provider request and no authorization to transfer. An explicit
     * Track MBID is authoritative for context; never retry as unique recording
     * when that slot fails. For a recording-only request the cache must contain
     * exactly one slot.
     */
    suspend fun prepareKnownRecording(
        catalogRecordingId:String,
        trackMbid:String?=null,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        if(catalogRecordingId.isBlank() || catalogRecordingId.length>180 ||
            catalogRecordingId.any(Char::isISOControl))return null
        suspend fun recordingMbid():String? {
            if(dao.recordingById(catalogRecordingId)==null)return null
            val mbid=dao.externalIdentitiesForEntity("musicbrainz","recording",catalogRecordingId)
                .singleOrNull()?.externalId ?:return null
            if(!Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(mbid))
                return null
            if(dao.entityIdForExternalIdentity("musicbrainz","recording",mbid)!=catalogRecordingId)
                return null
            return mbid
        }
        val mbid=recordingMbid() ?:return null
        val prepared=(if(trackMbid==null)prepareUniqueRecording(mbid,quality)
            else prepareRecordingFromSlot(mbid,trackMbid,quality)) ?:return null
        if(prepared.catalogRecordingId!=catalogRecordingId ||
            preflight(listOf(prepared))!=Preflight.READY ||
            recordingMbid()!=mbid)return null
        return prepared
    }

    /**
     * A logical remote playback tuple alone is not proof that an asset still
     * belongs to that Recording. Re-read the exact persisted MediaAsset and
     * reject a changed provider/recording association before and after the
     * read-only preparation. A provider's asset identity is not edition
     * proof: callers with release context must supply an independently
     * reconciled edition instead of substituting a recording-only request.
     */
    suspend fun prepareKnownAssetRecording(
        catalogRecordingId:String,mediaAssetId:String,providerKey:String,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        if(listOf(catalogRecordingId,mediaAssetId,providerKey).any {
                it.isBlank() || it.length>180 || it.any(Char::isISOControl)
            })return null
        val asset=dao.mediaAssetById(mediaAssetId) ?:return null
        if(asset.recordingId!=catalogRecordingId || asset.provider!=providerKey ||
            providerKey=="local-mediastore")return null
        val prepared=prepareKnownRecording(catalogRecordingId,quality=quality) ?:return null
        if(dao.mediaAssetById(mediaAssetId)!=asset)return null
        return prepared
    }

    /** The provider adapter must supply ONLY an independently verified edition
     * crosswalk, in canonical track order. Never build this from a search hit,
     * a cover, UPC alone, or a Discogs master. This validates the MB side of
     * that proof; it does not verify provider data or authenticate audio. */
    enum class ReconciledProvider { ITUNES, APPLE_MUSIC, DISCOGS }
    class ReconciledSlot(val sourceTrackKey:String,val recordingMbid:String,
        val mediumNumber:Int,val trackNumber:Int,
        /** Exact title supplied by the verified provider-track crosswalk.
         * Required for aliasing; never reconstructed from a search query. */
        val sourceTitle:String?=null) {
        override fun toString()="ReconciledSlot(redacted)"
    }
    class ReconciledEdition(val provider:ReconciledProvider,val sourceReleaseKey:String,
        val releaseMbid:String,val groupMbid:String,slots:List<ReconciledSlot>) {
        val slots:List<ReconciledSlot> = java.util.Collections.unmodifiableList(slots.toList())
        override fun toString()="ReconciledEdition(redacted)"
    }

    /** Single recording only: no album fallback, no provider-specific ranking,
     * no persistence or transfer authorization. Source adapter is responsible
     * for freshness, storefront, exact release and independent crosswalk proof. */
    suspend fun prepareReconciledRecording(edition:ReconciledEdition,
        sourceReleaseKey:String,sourceTrackKey:String,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedTrack? {
        fun safeKey(key:String)=key.isNotBlank() && key.length<=180 && !key.any(Char::isISOControl)
        if(!safeKey(sourceReleaseKey) || edition.sourceReleaseKey!=sourceReleaseKey ||
            !safeKey(sourceTrackKey) || edition.slots.size !in 1..64 ||
            edition.slots.any { !safeKey(it.sourceTrackKey) || it.mediumNumber<=0 || it.trackNumber<=0 } ||
            edition.slots.map { it.sourceTrackKey }.distinct().size!=edition.slots.size)return null
        val release=edition.releaseMbid.lowercase(Locale.ROOT)
        val group=edition.groupMbid.lowercase(Locale.ROOT)
        val cached=dao.acquisitionEditionSlots(release,group) ?:return null
        if(cached.size!=edition.slots.size || cached.zip(edition.slots).any { (mb,source) ->
            !mb.recordingMbid.equals(source.recordingMbid,ignoreCase=true) ||
                mb.mediumNumber!=source.mediumNumber || mb.trackNumber!=source.trackNumber
        })return null
        val index=edition.slots.indexOfFirst { it.sourceTrackKey==sourceTrackKey }
        val slot=cached.getOrNull(index) ?:return null
        val target=prepareRecordingFromTrack(release,slot.recordingMbid,slot.trackMbid,group,quality)
            ?.takeIf { it.intent.expectedDurationSeconds!=null } ?:return null
        if(dao.acquisitionEditionSlots(release,group)!=cached)return null
        return target
    }

    /**
     * Bridge independently checked source evidence to the local MB graph.
     * Track MBIDs as well as Recording MBIDs and positions must agree;
     * a Recording-only mapping cannot silently select another occurrence.
     * The provider's freshness still belongs to its adapter. The caller
     * must supply its currentness/permission fence explicitly; check it
     * before local work and immediately before returning the preview.
     */
    suspend fun prepareProviderEditionBatch(proof:A0ProviderEditionProof.Preview,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
        current:()->Boolean):PreparedProviderEditionBatch? {
        if(!providerObservationCurrent(current))return null
        val canonical=proof.canonical
        val source=proof.source
        val provider=when(source.key.provider) {
            A0ProviderEditionProof.Provider.ITUNES -> ReconciledProvider.ITUNES
            A0ProviderEditionProof.Provider.APPLE_MUSIC -> ReconciledProvider.APPLE_MUSIC
            A0ProviderEditionProof.Provider.DISCOGS -> ReconciledProvider.DISCOGS
        }
        val edition=ReconciledEdition(provider,source.key.releaseKey,
            canonical.releaseMbid,canonical.groupMbid,
            source.slots.zip(canonical.slots).map { (a,b) ->
                ReconciledSlot(a.key,b.recordingMbid,b.disc,b.track,a.title)
            })
        val result=prepareEditionBatch(edition,source.key.releaseKey,
            source.slots.map { it.key },quality,allowSingle=canonical.releaseTitle!=null) ?:return null
        if(result.entries.map { it.trackId }!=canonical.slots.map { it.trackMbid } ||
            !nativeFactsMatchLocal(canonical,result) ||
            !providerObservationCurrent(current))return null
        return PreparedProviderEditionBatch(result,proof)
    }

    /** Local-only legacy reconciliation snapshot. No provider lease. */
    class PreparedEditionBatch internal constructor(
        internal val edition:ReconciledEdition,
        internal val sourceReleaseKey:String,
        sourceTrackKeys:List<String>,
        internal val quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        entries:List<com.music.aria.download.SoulseekBatchPlan.Entry>,
        internal val allowSingle:Boolean=false,
    ) {
        internal val sourceTrackKeys:List<String> =
            java.util.Collections.unmodifiableList(sourceTrackKeys.toList())
        val entries:List<com.music.aria.download.SoulseekBatchPlan.Entry> =
            java.util.Collections.unmodifiableList(entries.toList())
        val authorizesTransfer:Boolean get()=false
        override fun toString()="PreparedEditionBatch(redacted)"
    }

    /**
     * Opaque provider preview: never expose queue entries or the local-only
     * batch. The adapter must use the provider-specific checkpoint; extracting
     * a list of PreparedTracks must not bypass proof lifetime.
     */
    class PreparedProviderEditionBatch internal constructor(
        private val local:PreparedEditionBatch,
        proof:A0ProviderEditionProof.Preview,
    ) {
        private val fence=A0ProviderEditionProof.Retained(proof)
        private val revoked=java.util.concurrent.atomic.AtomicBoolean(false)
        val trackCount:Int get()=local.entries.size
        val authorizesTransfer:Boolean get()=false
        val authorizesPublication:Boolean get()=false

        /**
         * The only bridge from an opaque provider preview to the existing
         * automatic queue. Entries are scoped to this callback and supplied
         * only after a fresh provider proof and exact local Room revalidation.
         * The callback must perform a short synchronous admission commit.
         */
        internal suspend fun withRevalidatedEntries(
            reader:A0MusicBrainzAcquisitionCatalogReader,
            fresh:A0ProviderEditionProof.Preview,
            current:()->Boolean,
            action:(List<com.music.aria.download.SoulseekBatchPlan.Entry>)->Boolean,
        ):Boolean {
            if(!revalidate(reader,fresh,current))return false
            if(local.entries.size!=trackCount || local.entries.isEmpty() ||
                local.entries.any { entry ->
                    val prepared=entry.prepared
                    prepared==null ||
                        prepared.scope!=Scope.EXACT_EDITION ||
                        !prepared.scopeMatchesIntent
                } || !com.music.aria.download.SoulseekBatchPlan.scopesMatchBatch(local.entries))
                return false
            // Keep the fresh source slot's identity in the actual admitted
            // entry. This is catalog provenance only; later enrichment must
            // still corroborate the exact durable local file before claiming IDs.
            val enrichedEntries=local.entries.map { entry ->
                val target=entry.prepared ?:return false
                val sourceIdentity=A0ProviderEditionProof.CatalogSlotIdentity.from(fresh,target)
                    ?:return false
                entry.copy(sourceIdentity=sourceIdentity).takeIf { it.canonicalMetadataMatches() }
                    ?:return false
            }
            if(!reader.providerObservationCurrent(current))return false
            return action(enrichedEntries)
        }

        internal suspend fun revalidate(reader:A0MusicBrainzAcquisitionCatalogReader,
            fresh:A0ProviderEditionProof.Preview,current:()->Boolean):Boolean {
            if(revoked.get())return false
            fun currentProof():Boolean {
                if(revoked.get())return false
                val valid=fence.revalidate(fresh.source,fresh.canonical,fresh.crosswalk,
                    reader.providerObservationCurrent(current))
                if(!valid)revoked.set(true)
                return valid && !revoked.get()
            }
            return try {
                if(!currentProof())false
                else if(!reader.revalidateEditionLocally(local) ||
                    !reader.nativeFactsMatchLocal(fresh.canonical,local)) {
                    revoked.set(true)
                    false
                }else currentProof()
            }catch(cancelled:kotlinx.coroutines.CancellationException) {
                revoked.set(true)
                throw cancelled
            }catch(_:Exception) {
                revoked.set(true)
                false
            }
        }

        override fun toString()="PreparedProviderEditionBatch(redacted)"
    }

    /**
     * Read-only preparation of an exact edition from a caller-supplied,
     * independently verified complete crosswalk. Request order must match
     * that proof, and every local slot, group, recording and position must
     * agree. Do not accept a partial cached list as an album, or substitute
     * recording-only requests for slots that fail. No transfer authority.
     */
    suspend fun prepareReconciledEditionBatch(
        edition:ReconciledEdition,sourceReleaseKey:String,sourceTrackKeys:List<String>,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot=
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ):PreparedEditionBatch? =
        prepareEditionBatch(edition,sourceReleaseKey,sourceTrackKeys,quality,allowSingle=false)

    /** A complete one-track edition is allowed only at the independently
     * verified provider-proof boundary; the legacy album-batch API stays bounded. */
    private suspend fun prepareEditionBatch(
        edition:ReconciledEdition,sourceReleaseKey:String,sourceTrackKeys:List<String>,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,allowSingle:Boolean,
    ):PreparedEditionBatch? {
        fun safeKey(key:String)=key.isNotBlank() && key.length<=180 && !key.any(Char::isISOControl)
        if(!safeKey(sourceReleaseKey) || sourceReleaseKey!=edition.sourceReleaseKey ||
            edition.slots.size !in (if(allowSingle) 1 else 2)..64 ||
            sourceTrackKeys!=edition.slots.map { it.sourceTrackKey } ||
            sourceTrackKeys.any { !safeKey(it) } ||
            sourceTrackKeys.distinct().size!=sourceTrackKeys.size)return null
        val release=edition.releaseMbid.lowercase(Locale.ROOT)
        val group=edition.groupMbid.lowercase(Locale.ROOT)
        val cached=dao.acquisitionEditionSlots(release,group) ?:return null
        if(cached.size!=edition.slots.size ||
            cached.map { it.recordingMbid }.distinct().size!=cached.size ||
            cached.zip(edition.slots).any { (mb,source) ->
                !mb.recordingMbid.equals(source.recordingMbid,ignoreCase=true) ||
                    mb.mediumNumber!=source.mediumNumber || mb.trackNumber!=source.trackNumber
            })return null
        val prepared=cached.map { slot ->
            prepareTrack(release,slot.recordingMbid,slot.trackMbid,group,quality)
                ?.takeIf { it.intent.expectedDurationSeconds!=null } ?:return null
        }
        val entries=prepared.map {
            com.music.aria.download.SoulseekBatchPlan.fromPrepared(it) ?:return null
        }
        if(!com.music.aria.download.SoulseekBatchPlan.scopesMatchBatch(entries) ||
            preflight(prepared)!=Preflight.READY ||
            dao.acquisitionEditionSlots(release,group)!=cached)return null
        return PreparedEditionBatch(edition,sourceReleaseKey,sourceTrackKeys,quality,entries,allowSingle)
    }

    /** Explicit fresh read at a subsequent checkpoint; does not refresh or
     * authenticate the provider's original proof. Its owner must still revoke
     * the snapshot when the provider/source edition changes.
     */
    suspend fun revalidateReconciledEditionBatch(batch:PreparedEditionBatch):Boolean =
        revalidateEditionLocally(batch)

    /**
     * Caller supplies a fresh independently checked provider observation.
     * A failed local or source check permanently invalidates this preview.
     * Checkpoints are not an atomic transaction over the provider and Room.
     */
    suspend fun revalidateProviderEditionBatch(batch:PreparedProviderEditionBatch,
        fresh:A0ProviderEditionProof.Preview,current:()->Boolean):Boolean =
        batch.revalidate(this,fresh,current)

    private fun providerObservationCurrent(current:()->Boolean):Boolean = try {
        current()
    }catch(cancelled:kotlinx.coroutines.CancellationException) {
        throw cancelled
    }catch(_:Exception) {
        false
    }

    /** A matching MBID is necessary but not sufficient: stale Room facts
     * would otherwise replace the independently observed recording intent.
     * Compare exact native MB title/credit/duration, NOT a vendor display title.
     * No writes or inferred credit, and no rounding away contradictory duration. */
    private suspend fun nativeFactsMatchLocal(canonical:A0ProviderEditionProof.Canonical,
        batch:PreparedEditionBatch):Boolean {
        val album=canonical.releaseTitle ?:return canonical.slots.all { it.facts==null }
        if(batch.entries.size!=canonical.slots.size)return false
        for((slot,entry) in canonical.slots.zip(batch.entries)) {
            val facts=slot.facts ?:return false
            val credit=facts.artistCredit?.takeIf(String::isNotBlank) ?:return false
            val duration=facts.durationMs?.takeIf { it in 15_000L..7_200_000L } ?:return false
            val selection=dao.acquisitionTrackSelection(canonical.releaseMbid,
                slot.recordingMbid,slot.trackMbid) ?:return false
            if(selection.groupMbid!=canonical.groupMbid ||
                selection.release.title!=album || selection.track.title!=facts.title ||
                selection.track.artistDisplay!=credit || selection.track.durationMs!=duration ||
                selection.track.mediumNumber!=slot.disc || selection.track.trackNumber!=slot.track)
                return false
            val target=entry.prepared ?:return false
            if(target.trackMbid!=slot.trackMbid || target.catalogRecordingId!=selection.track.recordingId ||
                target.query!=SoulseekDownloadRouting.automaticQuery(credit,facts.title,true) ||
                target.intent.requestedAlbum!=album ||
                target.intent.expectedDurationSeconds!=((duration+500L)/1000L).toInt())return false
        }
        return true
    }

    private suspend fun revalidateEditionLocally(batch:PreparedEditionBatch):Boolean {
        val fresh=prepareEditionBatch(batch.edition,batch.sourceReleaseKey,
            batch.sourceTrackKeys,batch.quality,batch.allowSingle) ?:return false
        return fresh.entries.size==batch.entries.size &&
            batch.entries.zip(fresh.entries).all { (before,after) ->
                val old=before.prepared
                val current=after.prepared
                old!=null && current!=null && before.canonicalMetadataMatches() &&
                    old.matchesFresh(current)
            }
    }

    /**
     * Recovery reference only, never a batch download. Require the caller's
     * independently verified COMPLETE ordered crosswalk and compare every
     * slot against the local graph. A cache listing alone cannot establish
     * provider completeness. Reject a stale target or partial reference.
     */
    suspend fun prepareRecoverySiblings(target:PreparedTrack,edition:ReconciledEdition):
        List<com.music.aria.download.SoulseekBatchPlan.Entry>? {
        val intent=target.intent
        val ids=intent.ids ?:return null
        val release=ids.releaseMbid ?:return null
        val group=ids.releaseGroupMbid ?:return null
        if(!target.scopeMatchesIntent || target.scope!=Scope.RECORDING_IN_RELEASE_CONTEXT ||
            intent.requestedVersion.isNotEmpty() || intent.expectedDurationSeconds==null ||
            !edition.releaseMbid.equals(release,ignoreCase=true) ||
            !edition.groupMbid.equals(group,ignoreCase=true) ||
            edition.slots.size !in 4..64)return null
        fun safeKey(key:String)=key.isNotBlank() && key.length<=180 && !key.any(Char::isISOControl)
        if(!safeKey(edition.sourceReleaseKey) ||
            edition.slots.any { !safeKey(it.sourceTrackKey) } ||
            edition.slots.map { it.sourceTrackKey }.distinct().size!=edition.slots.size)return null
        val cached=dao.acquisitionEditionSlots(release,group) ?:return null
        if(cached.size!=edition.slots.size ||
            cached.map { it.recordingMbid }.distinct().size!=cached.size ||
            cached.zip(edition.slots).any { (mb,source) ->
                !mb.recordingMbid.equals(source.recordingMbid,ignoreCase=true) ||
                    mb.mediumNumber!=source.mediumNumber || mb.trackNumber!=source.trackNumber
            })return null
        val targetSlot=cached.singleOrNull { it.trackMbid==target.trackMbid &&
            it.recordingMbid==ids.recordingMbid } ?:return null
        val prepared=cached.map { slot ->
            prepareRecordingFromTrack(release,slot.recordingMbid,slot.trackMbid,group,intent.quality)
                ?.takeIf { it.intent.expectedDurationSeconds!=null } ?:return null
        }
        val fresh=prepared.single { it.trackMbid==targetSlot.trackMbid }
        if(fresh.query!=target.query || fresh.intent.title!=intent.title ||
            fresh.intent.artistCredits!=intent.artistCredits ||
            fresh.intent.requestedAlbum!=intent.requestedAlbum ||
            fresh.intent.expectedDurationSeconds!=intent.expectedDurationSeconds ||
            fresh.intent.requestedVersion!=intent.requestedVersion ||
            fresh.compatibilityRecordingIds!=target.compatibilityRecordingIds ||
            (target.mediumNumber!=null && target.mediumNumber!=fresh.mediumNumber) ||
            (target.trackNumber!=null && target.trackNumber!=fresh.trackNumber) ||
            prepared.any { it.intent.requestedAlbum!=intent.requestedAlbum } ||
            prepared.map { A0CandidateRank.tokens(it.intent.title) }.distinct().size!=prepared.size ||
            dao.acquisitionEditionSlots(release,group)!=cached)return null
        if(target.requiresUniqueRecordingSlot &&
            dao.acquisitionRecordingSlots(targetSlot.recordingMbid).singleOrNull()?.trackMbid!=target.trackMbid)
            return null
        return java.util.Collections.unmodifiableList(prepared.filter { it.trackMbid!=target.trackMbid }
            .map { com.music.aria.download.SoulseekBatchPlan.fromPrepared(it) ?:return null })
    }

    private suspend fun prepare(
        releaseMbid:String,recordingMbid:String,trackMbid:String,
        expectedGroupMbid:String?,quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        scope:Scope,
    ):PreparedTrack? {
        fun id(value:String)=value.lowercase(Locale.ROOT).takeIf {
            Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").matches(it)
        }
        val release=id(releaseMbid) ?:return null
        val recording=id(recordingMbid) ?:return null
        val track=id(trackMbid) ?:return null
        val expected=expectedGroupMbid?.let { id(it) ?:return null }
        val selection=dao.acquisitionTrackSelection(release,recording,track)
            ?:return null
        val group=selection.groupMbid?.let { id(it) ?:return null }
        if(expected!=null && expected!=group)return null
        val title=selection.track.title
        // A compilation's album artist is not the track artist.
        val artist=selection.track.artistDisplay?.takeIf(String::isNotBlank)
            ?:return null
        val album=selection.release.title?.takeIf(String::isNotBlank) ?:return null
        if(album.length>120 || SoulseekDownloadRouting.unsafeIdentity(album))return null
        val query=SoulseekDownloadRouting.automaticQuery(artist,title,true)
            ?:return null
        val duration=selection.track.durationMs?.takeIf { it in 15_000L..7_200_000L }
            ?.let { ((it+500L)/1000L).toInt() }
        val intent=runCatching {
            A0CanonicalAcquisitionIntent.confirmedCatalog(
                title=title,artistCredits=listOf(artist),requestedAlbum=album,
                ids=A0CanonicalAcquisitionIntent.CanonicalIds(recording,release,group),
                strictExactRelease=scope==Scope.EXACT_EDITION,expectedDurationSeconds=duration,quality=quality,
            )
        }.getOrNull() ?:return null
        return PreparedTrack(track,query,intent,selection.track.recordingId,scope,
            mediumNumber=selection.track.mediumNumber,trackNumber=selection.track.trackNumber)
    }

    /** Native MusicBrainz album acquisition: a complete fresh Release graph,
     * not a vendor crosswalk or a cached partial list. */
    suspend fun prepareDirectEdition(
        graph:com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
    ):List<PreparedTrack>? {
        val release=graph.musicBrainzId
        val group=graph.groupMbid ?:return null
        if(!directEditionComplete(graph))return null
        val tracks=graph.tracks.sortedWith(compareBy({it.mediumNumber},{it.trackNumber}))
        val local=dao.acquisitionEditionSlots(release,group) ?:return null
        if(local.size!=tracks.size || local.zip(tracks).any { (a,b) ->
                a.trackMbid!=b.trackMbid || a.recordingMbid!=b.recordingMbid ||
                    a.mediumNumber!=b.mediumNumber || a.trackNumber!=b.trackNumber
            })return null
        return tracks.map { row ->
            val prepared=prepareTrack(release,row.recordingMbid,row.trackMbid ?:return null,group,quality)
                ?:return null
            val intent=prepared.intent
            if(intent.title!=row.title || intent.artistCredits!=listOf(row.artistDisplay) ||
                intent.requestedAlbum!=graph.title || prepared.mediumNumber!=row.mediumNumber ||
                prepared.trackNumber!=row.trackNumber ||
                intent.expectedDurationSeconds!=row.durationMs?.let { ((it+500L)/1000L).toInt() })
                return null
            prepared
        }
    }

    companion object {
        internal fun directEditionComplete(graph:com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail):Boolean {
            val mbid=Regex("^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
            val tracks=graph.tracks
            return mbid.matches(graph.musicBrainzId) && graph.groupMbid?.let(mbid::matches)==true &&
                graph.isVideoOnlyContent!=true && graph.hasCompleteTracklist &&
                graph.completeness.countsExplicitAndExact && graph.completeness.offsetsValid &&
                graph.completeness.positionsExplicitUnique && tracks.size in 1..64 &&
                tracks.map { it.trackMbid }.distinct().size==tracks.size &&
                tracks.map { it.recordingMbid }.distinct().size==tracks.size &&
                tracks.map { it.mediumNumber to it.trackNumber }.distinct().size==tracks.size &&
                tracks.all { it.trackMbid?.let(mbid::matches)==true && mbid.matches(it.recordingMbid) &&
                    it.mediumNumber>0 && it.trackNumber>0 && !it.artistDisplay.isNullOrBlank() &&
                    it.title.isNotBlank() && (it.durationMs ?:0L) in 15_000L..7_200_000L }
        }
    }

    enum class Preflight { READY, STALE_TARGET, LOCAL_ASSET_CLAIM }

    /** Re-read exact edition slots after the queue wait, before any reservation
     * or peer request. The optional claim check is for non-Android callers;
     * Android acquisition performs a fresh readable-audio check on each local
     * MediaStore URI instead of treating a historical Room link as proof. */
    suspend fun preflight(
        tracks:List<PreparedTrack>,
        includeHistoricalLocalClaims:Boolean=true,
    ):Preflight {
        if(tracks.isEmpty())return Preflight.READY
        val recordings=ArrayList<String>(tracks.size)
        for(track in tracks) {
            val intent=track.intent
            val ids=intent.ids ?:return Preflight.STALE_TARGET
            val release=ids.releaseMbid ?:return Preflight.STALE_TARGET
            val recording=ids.recordingMbid ?:return Preflight.STALE_TARGET
            val group=ids.releaseGroupMbid ?:return Preflight.STALE_TARGET
            if(!track.scopeMatchesIntent || (tracks.size!=1 && track.scope!=Scope.EXACT_EDITION))
                return Preflight.STALE_TARGET
            val fresh=(if(track.requiresUniqueRecordingSlot) prepareUniqueRecording(recording,intent.quality)
                else prepare(release,recording,track.trackMbid,group,intent.quality,track.scope))
                ?:return Preflight.STALE_TARGET
            if(!track.matchesFresh(fresh))return Preflight.STALE_TARGET
            recordings.add(recording.lowercase(Locale.ROOT))
        }
        if(includeHistoricalLocalClaims &&
            dao.musicBrainzRecordingLocalAssetClaims(recordings.distinct()).isNotEmpty())
            return Preflight.LOCAL_ASSET_CLAIM
        return Preflight.READY
    }

    fun resolver()=A0CanonicalAcquisitionResolver(::lookup)
}
