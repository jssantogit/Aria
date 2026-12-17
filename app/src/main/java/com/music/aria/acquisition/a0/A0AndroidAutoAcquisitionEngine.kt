package com.music.aria.acquisition.a0

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import com.music.aria.BuildConfig
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import com.music.aria.download.A1AndroidDownloadDestination
import com.music.aria.download.A1DownloadDestinationPolicy
import com.music.aria.download.A3AndroidAcquisitionLedger
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.A3AutomaticReservationScope
import com.music.aria.download.A4CurrentLocalAssetProof
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.io.IOException
import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.download.SoulseekAutoQueueAdmission
import com.music.aria.data.model.Song

/**
 * Automatic selection is the default for explicit download requests.
 * Preserve an existing explicit disable; corrupt preferences fail closed.
 * No network or transfer starts without a user download request.
 */
internal object A0AndroidAutoConsent {
    private const val PREFS="bitchord_soulseek_auto_v1"
    private const val ENABLED="explicit_unattended_selection"
    private const val REVISION="explicit_unattended_selection_revision"

    // Even epochs identify stable snapshots. An explicit write retires all
    // process-local tickets, including when a corrupt revision is repaired.
    // Readers never acquire the settings writer's monitor (provider/session
    // gates may already be held when a ticket is checked).
    private val epoch=AtomicLong(0L)
    data class Ticket internal constructor(val revision:Long,internal val processEpoch:Long)

    fun capture(context:Context):Ticket? {
        val before=epoch.get()
        if((before and 1L)!=0L || !enabled(context))return null
        val revision=revision(context) ?:return null
        return Ticket(revision,before).takeIf { epoch.get()==before }
    }

    fun isCurrent(context:Context,ticket:Ticket?):Boolean =
        ticket!=null && capture(context)==ticket

    fun enabled(context:Context):Boolean = runCatching {
        context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getBoolean(ENABLED,A0AutoConsentPolicy.DEFAULT_ENABLED)
    }.getOrDefault(false) // Corrupted/incorrect preference type remains OFF.

    /** Process-independent revocation fence for a preview captured before a consent change. */
    fun revision(context:Context):Long? = runCatching {
        context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getLong(REVISION,0L).takeIf { it>=0L }
    }.getOrNull()

    /** To be called ONLY by the explicit settings control. Every action revokes older previews. */
    @Synchronized fun updateFromUserAction(context:Context,enabled:Boolean):Boolean {
        epoch.incrementAndGet()
        return try {
            runCatching {
                val preferences=context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
                val old=runCatching { preferences.getLong(REVISION,0L) }.getOrDefault(-1L)
                val next=if(old<0L || old==Long.MAX_VALUE) 0L else old+1L
                preferences.edit().putBoolean(ENABLED,enabled).putLong(REVISION,next).commit()
            }.getOrDefault(false)
        } finally {
            epoch.incrementAndGet()
        }
    }
}

/**
 * Full backend wiring: fresh discovery -> bounded source aggregation ->
 * conservative candidate selection -> fresh authenticated P/F ->
 * Android MediaExtractor technical check -> A3/A2 durable publication.
 *
 * Invoked only from the explicitly requested devDebug Downloads foreground
 * queue, off-main on Dispatchers.IO. No automatic launch at startup, no
 * unattended background scanning and no production-flavor P/F transport.
 */
internal object A0AndroidAutoAcquisitionEngine {
    private enum class EngineGate {
        REQUEST_NOT_EXPLICIT, OPT_IN_OFF, PILOT_DISABLED, INVALID_CANONICAL_TARGET,
        NETWORK_RESTRICTED, DOWNLOAD_DESTINATION_UNAVAILABLE,
        CONSENT_POLICY_REJECTED, SESSION_STOP,
        CREDENTIALS_UNAVAILABLE, ACCOUNT_INVALID,
        CANONICAL_TARGET_STALE, CANONICAL_LIBRARY_UNAVAILABLE, LOCAL_ASSET_CLAIM,
        SCRATCH_CLEANUP_FAILED, NATIVE_EVIDENCE_REVOKED, READY_TO_RESERVE,
    }
    private fun refused(size:Int):A0AutoDiscoveryCoordinator.Report =
        A0AutoDiscoveryCoordinator.Report(
            0,A0AutoBatchExecutor.Report(
                List(size){A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW},0))

    /** Historical Room identity edges or URIs that no longer open are not duplicates. */
    private suspend fun hasReadableMusicBrainzLocalAsset(
        context:Context,recordingMbid:String?,
    ):Boolean = recordingMbid?.let {
        hasReadableMusicBrainzLocalAsset(context,listOf(it))
    } ?: false

    private suspend fun hasReadableMusicBrainzLocalAsset(
        context:Context,recordingMbids:List<String>,
    ):Boolean {
        val ids=recordingMbids.map { it.lowercase(java.util.Locale.ROOT) }.distinct()
        if(ids.isEmpty())return false
        val dao=CanonicalCatalogDatabase.get(context.applicationContext).catalogDao()
        return dao.musicBrainzRecordingLocalAssetClaims(ids).any { claim ->
            claim.provider=="local-mediastore" && isReadableLocalAudio(context,claim.uri)
        }
    }

    private fun isReadableLocalAudio(context:Context,rawUri:String):Boolean = runCatching {
        val uri=Uri.parse(rawUri)
        A4CurrentLocalAssetProof.isPlayableMediaStoreAsset("local-mediastore",rawUri) {
            context.contentResolver.openFileDescriptor(uri,"r")?.use { descriptor ->
                if(descriptor.statSize<=0L)return@use false
                val retriever=MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context,uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.let { it>0L }==true
                }finally { runCatching { retriever.release() } }
            }==true
        }
    }.getOrDefault(false)

    fun run(
        context:Context,
        entries:List<SoulseekBatchPlan.Entry>,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        userRequested:Boolean,
        isCancelled:()->Boolean,
        onSlotResolved:(Int,A0AutoBatchExecutor.TrackStatus)->Unit={ _,_ -> },
        onSlotSearching:(Int)->Unit={},
        onSlotTransferring:(Int)->Unit={},
        onCandidateDecision:(Int,A0AutoCandidateSelectionPolicy.Decision)->Unit={ _,_ -> },
        onCohesionEvidence:(Int,A0ReleaseCohesionPolicy.Assessment)->Unit={ _,_ -> },
        onCacheEvidence:(Int,A0AutoDiscoveryCoordinator.CacheEvidence)->Unit={ _,_ -> },
        /** Ephemeral, read-only search offers for explicit manual review. */
        onSlotEvidence:(Int,List<A0ObservedCandidateHandoff.Choice>)->Unit={ _,_ -> },
        /** Only invoked AFTER A3 durably proves zero P/F for the whole album. */
        onUnusedReservationReleased:()->Unit={},
        /** Only original track IDs whose untouched A3 slots were durably removed. */
        onUnusedSlotsReleased:(Set<String>)->Unit={},
        /** Engine stopped before any durable reservation was attempted. */
        onPreReservationRefused:()->Unit={},
        sourceSongs:List<Song> = emptyList(),
        admittedGeneration:Long? = null,
        admittedConsent:A0AndroidAutoConsent.Ticket? = null,
        sourceBrowseId:String? = null,
        nativeEvidence:A0NativeEditionPreparation.EvidenceTicket? = null,
        diagnosticScope:Int=A0AcquisitionDiagnostics.newScope(),
        preResolvedTrackStatuses:Map<String,A0AutoBatchExecutor.TrackStatus> = emptyMap(),
    ):A0AutoDiscoveryCoordinator.Report {
        val app=context.applicationContext
        val traceScope=diagnosticScope
        fun gate(reason:EngineGate):A0AutoDiscoveryCoordinator.Report {
            A0AcquisitionDiagnostics.emit(traceScope,
                A0AcquisitionDiagnostics.Phase.ENGINE_REFUSAL,
                reason,count=entries.size)
            onPreReservationRefused()
            return refused(entries.size)
        }
        // Zero socket, vault and journal calls until the user opts in AND
        // this specific request was initiated with a download tap.
        val pilot=com.music.aria.download.A4AcquisitionAvailability.automatic
        val optedIn=A0AndroidAutoConsent.isCurrent(app,admittedConsent)
        if(!userRequested)return gate(EngineGate.REQUEST_NOT_EXPLICIT)
        if(!optedIn)return gate(EngineGate.OPT_IN_OFF)
        if(!pilot)return gate(EngineGate.PILOT_DISABLED)
        // The worker is also an authority boundary. Repeat the full pure
        // queue contract before touching settings, storage or the journal.
        if(!SoulseekAutoQueueAdmission.allows(entries,userRequested,optedIn,pilot,
                downloadsAllowed=true) ||
            !SoulseekAutoQueueAdmission.allowsSourceSongs(entries,sourceSongs) ||
            !SoulseekAutoQueueAdmission.allowsNativeEditionRoute(
                sourceBrowseId,admittedGeneration,entries) ||
            entries.any { !it.matchesQuality(quality) })
            return gate(EngineGate.INVALID_CANONICAL_TARGET)
        val generation=admittedGeneration ?:return gate(EngineGate.SESSION_STOP)
        fun sourceEvidenceCurrent():Boolean =
            if(sourceBrowseId==null) nativeEvidence==null
            else nativeEvidence?.isClaimedFor(
                sourceBrowseId,ProviderRuntime.gateOrNull(),entries,generation,admittedConsent)==true
        if(!sourceEvidenceCurrent())return gate(EngineGate.NATIVE_EVIDENCE_REVOKED)
        if(preResolvedTrackStatuses.keys.any { id -> entries.none { it.trackId==id } } ||
            preResolvedTrackStatuses.values.any { it !in setOf(
                A0AutoBatchExecutor.TrackStatus.PUBLISHED,
                A0AutoBatchExecutor.TrackStatus.RECONCILE) })
            return gate(EngineGate.INVALID_CANONICAL_TARGET)
        if(!AppSettings.downloadsAllowedNow)
            return gate(EngineGate.NETWORK_RESTRICTED)
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "Automatic Soulseek downloads must run off the UI thread"
        }
        val dest=A1AndroidDownloadDestination.current(app)
        val ready=dest is A1DownloadDestinationPolicy.Resolution.Ready
        if(!ready)return gate(EngineGate.DOWNLOAD_DESTINATION_UNAVAILABLE)
        if(!A0AutoConsentPolicy.allows(
                userRequested,optedIn,pilot,AppSettings.downloadsAllowedNow,ready))
            return gate(EngineGate.CONSENT_POLICY_REJECTED)
        if(!SoulseekActiveSession.isDownloadSessionCurrent(generation))return gate(EngineGate.SESSION_STOP)
        val requestValidity=A0RequestValidityFence {
            !isCancelled() && A0AndroidAutoConsent.isCurrent(app,admittedConsent) &&
                AppSettings.downloadsAllowedNow &&
                SoulseekActiveSession.isDownloadSessionCurrent(generation) &&
                sourceEvidenceCurrent() && !Thread.currentThread().isInterrupted
        }
        fun stopped()=!requestValidity.isCurrent()
        if(stopped())return gate(EngineGate.SESSION_STOP)
        val canonicalTracks=entries.mapNotNull { it.prepared }
        // Reuse the same Room reader for initial batch admission and the
        // per-track checks injected into the actual P/F/publication port.
        val catalogReader=if(canonicalTracks.isNotEmpty()) {
            try {
                A0MusicBrainzAcquisitionCatalogReader(
                    CanonicalCatalogDatabase.get(app).catalogDao())
            }catch(_:Exception) { null }
        } else null
        fun canonicalPreflight(entry:SoulseekBatchPlan.Entry):
            A0AutoAcquisitionExecutor.CanonicalPreflight {
            entry.nativeSlot?.let { native ->
                if(!entry.canonicalMetadataMatches() || !sourceEvidenceCurrent() || stopped())
                    return A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET
                val claim=try {
                    runBlocking {
                        withTimeoutOrNull(5_000L) {
                            val db=CanonicalCatalogDatabase.get(app)
                            val dao=db.catalogDao()
                            val owner=dao.entityIdForExternalIdentity("apple_music_web","recording",native.slot.key)
                            val indexed=owner?.let {
                                dao.browseAssetsForRecordingIds(listOf("local-mediastore"),listOf(it))
                            }.orEmpty()
                            val assets=dao.mediaAssetsByIds(indexed.map { it.mediaAssetId }.distinct())
                            assets.any { it.provider=="local-mediastore" && isReadableLocalAudio(app,it.uri) }
                        }
                    }
                }catch(_:Exception) { null }
                return when(claim) {
                    null -> A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE
                    true -> A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM
                    false -> A0AutoAcquisitionExecutor.CanonicalPreflight.READY
                }
            }
            val prepared=entry.prepared
                ?:return A0AutoAcquisitionExecutor.CanonicalPreflight.LEGACY_UNVERIFIED
            val reader=catalogReader
                ?:return A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE
            val current=try {
                runBlocking {
                    withTimeoutOrNull(5_000L) {
                        val fresh=reader.preflight(listOf(prepared),includeHistoricalLocalClaims=false)
                        if(fresh!=A0MusicBrainzAcquisitionCatalogReader.Preflight.READY) fresh
                        else if(hasReadableMusicBrainzLocalAsset(app,prepared.intent.ids?.recordingMbid))
                            A0MusicBrainzAcquisitionCatalogReader.Preflight.LOCAL_ASSET_CLAIM
                        else A0MusicBrainzAcquisitionCatalogReader.Preflight.READY
                    }
                }
            }catch(_:Exception) { null }
            return when(current) {
                A0MusicBrainzAcquisitionCatalogReader.Preflight.READY ->
                    A0AutoAcquisitionExecutor.CanonicalPreflight.READY
                A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET ->
                    A0AutoAcquisitionExecutor.CanonicalPreflight.STALE_TARGET
                A0MusicBrainzAcquisitionCatalogReader.Preflight.LOCAL_ASSET_CLAIM ->
                    A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM
                null -> A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE
            }
        }
        if(canonicalTracks.isNotEmpty()) {
            // No catalog/network fallback on a failed or timed-out Room read.
            val preflight=try {
                runBlocking {
                    withTimeoutOrNull(5_000L) {
                        val fresh=catalogReader?.preflight(
                            canonicalTracks,includeHistoricalLocalClaims=false)
                        if(fresh!=A0MusicBrainzAcquisitionCatalogReader.Preflight.READY) fresh
                        else if(hasReadableMusicBrainzLocalAsset(app,
                                canonicalTracks.mapNotNull { it.intent.ids?.recordingMbid }))
                            A0MusicBrainzAcquisitionCatalogReader.Preflight.LOCAL_ASSET_CLAIM
                        else A0MusicBrainzAcquisitionCatalogReader.Preflight.READY
                    }
                }
            }catch(_:Exception) { null }
            when(preflight) {
                null -> return gate(EngineGate.CANONICAL_LIBRARY_UNAVAILABLE)
                A0MusicBrainzAcquisitionCatalogReader.Preflight.STALE_TARGET ->
                    return gate(EngineGate.CANONICAL_TARGET_STALE)
                A0MusicBrainzAcquisitionCatalogReader.Preflight.LOCAL_ASSET_CLAIM ->
                    return gate(EngineGate.LOCAL_ASSET_CLAIM)
                A0MusicBrainzAcquisitionCatalogReader.Preflight.READY -> Unit
            }
        }
        for(entry in entries.filter { it.nativeSlot!=null }) {
            when(canonicalPreflight(entry)) {
                A0AutoAcquisitionExecutor.CanonicalPreflight.READY -> Unit
                A0AutoAcquisitionExecutor.CanonicalPreflight.LOCAL_ASSET_CLAIM ->
                    return gate(EngineGate.LOCAL_ASSET_CLAIM)
                A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE ->
                    return gate(EngineGate.CANONICAL_LIBRARY_UNAVAILABLE)
                else -> return gate(EngineGate.CANONICAL_TARGET_STALE)
            }
        }
        if(stopped())return gate(EngineGate.SESSION_STOP)
        // Do not permanently reserve a recording just because an account
        // was never configured. This read opens NO socket and the secret is
        // wiped immediately; the authenticated transport reads it freshly.
        val account=runCatching {
            SoulseekCredentialVault(app).read()
        }.getOrNull() ?: return gate(EngineGate.CREDENTIALS_UNAVAILABLE)
        try {
            if(account.username.isBlank())return gate(EngineGate.ACCOUNT_INVALID)
        }finally {
            account.erase()
        }
        if(stopped())return gate(EngineGate.SESSION_STOP)
        // There must not be another auto P/F worker inside this private cache:
        // Downloads.autoMutex serializes the entire run. Clear crash leftovers
        // BEFORE irreversible A3 reservation so cleanup failure does not
        // poison the canonical identity of an otherwise unattempted track.
        try { A0AutoScratchRecovery.clean(app.cacheDir) }
        catch(_:Exception) { return gate(EngineGate.SCRATCH_CLEANUP_FAILED) }
        if(stopped())return gate(EngineGate.SESSION_STOP)
        A0AcquisitionDiagnostics.emit(traceScope,
            A0AcquisitionDiagnostics.Phase.ENGINE_STAGE,
            reason=EngineGate.READY_TO_RESERVE,count=entries.size)

        val originalIndexByTrackId=entries.mapIndexed { index,entry -> entry.trackId to index }.toMap()
        preResolvedTrackStatuses.forEach { (trackId,status) ->
            val index=checkNotNull(originalIndexByTrackId[trackId])
            try { onSlotResolved(index,status) } catch(_:Exception) {}
        }
        val workEntries=entries.filterNot { it.trackId in preResolvedTrackStatuses }
        if(workEntries.isEmpty()) {
            return A0AutoDiscoveryCoordinator.Report(0,A0AutoBatchExecutor.Report(
                entries.map { preResolvedTrackStatuses[it.trackId]
                    ?: A0AutoBatchExecutor.TrackStatus.PUBLISHED },0))
        }

        // Atomic on the A3 journal BEFORE search, login or peer discovery.
        // Reboot does not erase this reservation: a duplicate recording ID
        // or same artist/title+release fingerprint fails closed.
        val jobs=workEntries.associate { it.trackId to UUID.randomUUID().toString() }
        workEntries.forEach { entry ->
            val index=checkNotNull(originalIndexByTrackId[entry.trackId])
            A0AcquisitionDiagnostics.receipt(traceScope,checkNotNull(jobs[entry.trackId]),
                A0AcquisitionDiagnostics.Phase.RECEIPT_LINK,slot=index)
        }
        A0AcquisitionDiagnostics.emit(traceScope,A0AcquisitionDiagnostics.Phase.RESERVATION_START,count=workEntries.size)
        try { A3AndroidAcquisitionLedger.get(app).reserveAutomaticBatch(
                workEntries.map { entry ->
                entry.toA3AutomaticSlot(checkNotNull(jobs[entry.trackId]),quality)
            },
            commitGuard={ commit ->
                // Atomic with Soulseek account generation revocation:
                // a stale worker cannot permanently claim a recording while
                // another thread is logging out or replacing credentials.
                SoulseekActiveSession.commitIfCurrent(generation) {
                    if(stopped())throw IOException("Auto reservation revoked")
                    commit()
                }
            },
        )
        } catch(error:Exception) {
            if(error is com.music.aria.download.A3AcquisitionLedger.AutomaticIdentityAlreadyReserved) {
                A0AcquisitionDiagnostics.emit(traceScope,A0AcquisitionDiagnostics.Phase.RESERVATION_RESULT,
                    A0AcquisitionDiagnostics.AdmissionReason.DUPLICATE_RESERVATION,
                    count=error.conflictingPhases.values.sum().coerceIn(0,100_000))
                error.conflictingPhases.forEach { (phase,count) ->
                    A0AcquisitionDiagnostics.detail(traceScope,
                        A0AcquisitionDiagnostics.Phase.RESERVATION_RESULT,
                        stage=phase,
                        reason=A0AcquisitionDiagnostics.AdmissionReason.DUPLICATE_RESERVATION,
                        count=count)
                }
            } else {
                A0AcquisitionDiagnostics.emit(traceScope,A0AcquisitionDiagnostics.Phase.RESERVATION_RESULT,
                    A0AcquisitionDiagnostics.fault(error))
            }
            throw error
        }
        A0AcquisitionDiagnostics.emit(traceScope,A0AcquisitionDiagnostics.Phase.RESERVATION_RESULT,
            A0AcquisitionDiagnostics.AdmissionReason.READY,count=workEntries.size)
        // Cover cancellation exactly after reservation as well as failure
        // constructing/closing discovery. A3 only releases if all slots are
        // still REQUESTED; no transfer, media URI or receipt can be erased.
        val outcome=A3AutomaticReservationScope(
            A3AndroidAcquisitionLedger.get(app)
        ).run(
            jobs.values.toList(),
            onDurablyReleased=onUnusedReservationReleased,
        ) {
            if(stopped())refused(workEntries.size)
            else {
                val discovery=A0FreshAutoSearchTransport(app,generation,quality,parentScope=traceScope)
                val executor=A0AutoBatchExecutor { entry ->
                    val slotIndex=checkNotNull(originalIndexByTrackId[entry.trackId])
                    val transferScope=A0AcquisitionDiagnostics.childScope(traceScope,slotIndex)
                    A0AcquisitionDiagnostics.emit(transferScope,
                        A0AcquisitionDiagnostics.Phase.TRANSPORT_START,
                        slot=slotIndex)
                    A0AndroidAutoAcquisitionPort(
                        app,generation,
                        A0FreshAuthenticatedAutoTransport(
                            app,generation,transferScope),
                        jobId=checkNotNull(jobs[entry.trackId]),
                        reservedAutomatic=true,
                        diagnosticScope=transferScope,
                        onTransferStarting={
                            try {onSlotTransferring(slotIndex)}
                            catch(_:Exception){}
                        },
                        sourceSong=sourceSongs.firstOrNull { it.videoId==entry.trackId }
                            ?: Song(
                                videoId=entry.trackId,
                                title=entry.query.substringAfter(" - ",entry.query),
                                artist=entry.query.substringBefore(" - ","Artista"),
                                thumbnailUrl=null,albumName=entry.album,
                            ),
                        canonicalPreflightCheck={canonicalPreflight(entry)},
                        sourceEntry=entry
                    )
                }
                A0AutoDiscoveryCoordinator(discovery,executor).run(
                    entries,quality,userRequested=true,optedIn=true,
                    isCancelled=::stopped,
                    stillAuthorized={
                        SoulseekActiveSession.isDownloadSessionCurrent(generation) &&
                            A0AndroidAutoConsent.isCurrent(app,admittedConsent) &&
                            sourceEvidenceCurrent()
                    },
                    onSlotResolved=onSlotResolved,
                    onSlotSearching=onSlotSearching,
                    onCandidateDecision=onCandidateDecision,
                    onCohesionEvidence=onCohesionEvidence,
                    onCacheEvidence=onCacheEvidence,
                    onSlotEvidence=onSlotEvidence,
                    onV2Shadow={ index,report -> A0AcquisitionDiagnostics.emitV2Shadow(
                        traceScope,index,report) },
                    preResolvedTrackStatuses=preResolvedTrackStatuses,
                )
            }
        }
        // Normal completion only: do not infer rollback from a UI status.
        // A3 independently verifies REQUESTED after the discovery/transfer
        // scope returns; an exceptional exit retains all partial reservations.
        if(!outcome.unusedReservationReleased && outcome.value.batch.results.size==entries.size) {
            val workTrackIds=workEntries.mapTo(HashSet()) { it.trackId }
            val eligible=entries.zip(outcome.value.batch.results)
                .filter { (_,status) ->
                    status==A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW ||
                        status==A0AutoBatchExecutor.TrackStatus.NOT_STARTED
                }.mapNotNull { (entry,status) ->
                    if(entry.trackId in workTrackIds && status in setOf(
                            A0AutoBatchExecutor.TrackStatus.MANUAL_REVIEW,
                            A0AutoBatchExecutor.TrackStatus.NOT_STARTED))
                        jobs[entry.trackId] else null
                }.toSet()
            val released=A3AndroidAcquisitionLedger.get(app)
                .releaseUntransferredAutomaticSlots(jobs.values.toList(),eligible)
            if(released.isNotEmpty()) {
                onUnusedSlotsReleased(jobs.filterValues { it in released }.keys.toSet())
            }
            val failedEligible=entries.zip(outcome.value.batch.results)
                .filter { (entry,status) -> entry.trackId in workTrackIds &&
                    status==A0AutoBatchExecutor.TrackStatus.ATTEMPT_FAILED }
                .mapNotNull { (entry,_) -> jobs[entry.trackId] }.toSet()
            val retryable=A3AndroidAcquisitionLedger.get(app)
                .releaseRetryableFailedAutomaticSlots(jobs.values.toList(),failedEligible)
            if(retryable.isNotEmpty()) {
                // This callback updates the in-process duplicate fence only
                // after the A3 journal durably proves these failed slots have
                // no committed or uncertain destination.
                onUnusedSlotsReleased(jobs.filterValues { it in retryable }.keys.toSet())
            }
        }
        // Rewrap without discarding the coordinator's measured browse count.
        return outcome.value.withReservationReleased(outcome.unusedReservationReleased)
    }
}
