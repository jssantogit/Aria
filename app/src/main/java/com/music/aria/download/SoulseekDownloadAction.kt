package com.music.aria.download

import android.content.Context
import com.music.aria.BuildConfig
import com.music.aria.data.model.Song
import com.music.aria.data.settings.AppSettings
import com.music.aria.acquisition.a0.A0AcquisitionDiagnostics
import com.music.aria.acquisition.a0.A0AcquisitionDiagnostics.AdmissionReason
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.acquisition.a0.A0SoulseekQualityProfiles
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Shared explicit download action. UI and instrumentation enter the same queue. */
internal object SoulseekDownloadAction {
    enum class Result { UNSUPPORTED, NETWORK_RESTRICTED, REFUSED, QUEUED }

    /** Preserve the A0 slot IDs and order for the Library's partial album card. */
    internal fun nativeCollectionSongs(
        target: DownloadTarget,
        entries: List<SoulseekBatchPlan.Entry>,
        artworkUrl: String?,
    ): List<Song> = entries.map { entry ->
        val parts = entry.query.split(" - ", limit = 2)
        Song(
            videoId = entry.trackId,
            title = parts.getOrElse(1) { entry.query },
            artist = parts.firstOrNull().orEmpty(),
            thumbnailUrl = artworkUrl,
            albumName = target.title,
        )
    }

    sealed interface NativeEditionPreparation {
        data class Ready(val preview:com.music.aria.acquisition.a0.A0NativeEditionPreparation.Preview):NativeEditionPreparation
        data class Refused(val reason:AdmissionReason):NativeEditionPreparation
    }

    internal fun nativePreparationRefusalMessage(reason:AdmissionReason):String=when(reason) {
        AdmissionReason.DOWNLOAD_PERMISSION_REQUIRED ->
            "Permita downloads do Soulseek em Configurações > Provedores > Downloads."
        AdmissionReason.CONSENT_REQUIRED ->
            "Ative downloads automáticos do Soulseek nas configurações de Downloads."
        AdmissionReason.NETWORK_RESTRICTED ->
            "Download bloqueado pela opção Somente Wi-Fi."
        else -> "Não foi possível preparar esta edição."
    }

    internal fun queueRefusalMessage(reason:Enum<*>?):String=when(reason?.name) {
        "SOURCE_ID_PREVIOUSLY_ATTEMPTED", "RELEASE_HINT_PREVIOUSLY_ATTEMPTED" ->
            "Esta edição contém faixas já tentadas anteriormente. Para evitar downloads duplicados, a fila não foi iniciada."
        else -> "Não foi possível preparar esta edição."
    }

    private fun start(count:Int=1):Int=A0AcquisitionDiagnostics.newScope().also {
        A0AcquisitionDiagnostics.emit(it,A0AcquisitionDiagnostics.Phase.ACTION_START,count=count)
    }
    private fun refused(scope:Int,reason:AdmissionReason) {
        A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_REFUSED,reason)
    }
    private fun ready(scope:Int) {
        A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_READY)
    }

    /**
     * Explicit native edition preparation; may import a missing, verified
     * MusicBrainz graph, never media. This is not a menu-render prefetch
     * and must never be reported as QUEUED. It keeps the original
     * route, consent, quality and account generation throughout the read.
     * The DOWNLOAD ticket is observed, not bound to any physical socket.
     */
    suspend fun prepareNativeEdition(
        context:Context,sourceReleaseKey:String,userRequested:Boolean,current:()->Boolean,
    ):NativeEditionPreparation =
        withContext(Dispatchers.IO) {
            val app=context.applicationContext
            val scope=start()
            fun refuse(reason:AdmissionReason)=NativeEditionPreparation.Refused(reason).also {
                refused(scope,reason)
            }
            val blocked=when {
                !userRequested -> AdmissionReason.REQUEST_NOT_EXPLICIT
                !A4AcquisitionAvailability.automatic -> AdmissionReason.BUILD_UNAVAILABLE
                !A0AndroidAutoConsent.enabled(app) -> AdmissionReason.CONSENT_REQUIRED
                !AppSettings.downloadsAllowedNow -> AdmissionReason.NETWORK_RESTRICTED
                com.music.aria.acquisition.a0.A0NativeEditionPreparation.parse(sourceReleaseKey)==null ->
                    AdmissionReason.INVALID_NATIVE_ROUTE
                else -> null
            }
            if(blocked!=null) return@withContext refuse(blocked)
            val consentTicket=A0AndroidAutoConsent.capture(app) ?: run {
                return@withContext refuse(AdmissionReason.CONSENT_REQUIRED)
            }
            try {
                val gate=com.music.aria.data.providers.ProviderRuntime.gateOrNull()
                    ?:run { return@withContext refuse(AdmissionReason.PROVIDER_GATE_MISSING) }
                val lease=com.music.aria.data.providers.ProviderReadLease.acquire(gate,listOf(
                    com.music.aria.data.providers.ProviderCapability.DOWNLOAD to
                        com.music.aria.data.providers.ProviderKey("soulseek")
                )) ?:run { return@withContext refuse(AdmissionReason.DOWNLOAD_PERMISSION_REQUIRED) }
                if(!com.music.aria.acquisition.a0.SoulseekActiveSession.bindDownloadPermission(gate)) {
                    return@withContext refuse(AdmissionReason.DOWNLOAD_PERMISSION_REQUIRED)
                }
                val generation=com.music.aria.acquisition.a0.SoulseekActiveSession.generation()
                val profile=AppSettings.downloadQualityProfile.value
                val custom=AppSettings.downloadCustomOptions.value
                val quality=A0SoulseekQualityProfiles.snapshot(profile,custom)
                val database=CanonicalCatalogDatabase.get(app)
                val reader=A0MusicBrainzAcquisitionCatalogReader(database.catalogDao())
                val hydrator=com.music.aria.acquisition.a0.A0VerifiedEditionCacheHydrator(database)
                val preview=withTimeoutOrNull(45_000L) {
                    com.music.aria.acquisition.a0.A0NativeEditionPreparation.forReader(reader,hydrator,diagnosticScope=scope).prepare(
                        sourceReleaseKey,userRequested,quality,
                        current={
                            lease.isCurrent() &&
                                com.music.aria.data.providers.ProviderRuntime.gateOrNull()===gate &&
                                com.music.aria.acquisition.a0.SoulseekActiveSession.isCurrent(generation) &&
                                A0AndroidAutoConsent.isCurrent(app,consentTicket) &&
                                AppSettings.downloadsAllowedNow &&
                                AppSettings.downloadQualityProfile.value==profile &&
                                AppSettings.downloadCustomOptions.value==custom && current()
                        },
                        registerCancellation=lease::cancelJobOnRevoke,
                        commitLease=lease,
                        expectedDownloadGeneration=generation,
                        expectedConsent=consentTicket,
                        diagnosticScope=scope,
                    )
                }
                if(preview==null) return@withContext refuse(AdmissionReason.NATIVE_PREPARATION_UNAVAILABLE)
                ready(scope)
                NativeEditionPreparation.Ready(preview)
            }catch(cancelled:CancellationException) {
                refused(scope,AdmissionReason.PREPARATION_CANCELLED); throw cancelled
            }
            catch(error:Exception) {
                A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_REFUSED,
                    A0AcquisitionDiagnostics.fault(error))
                NativeEditionPreparation.Refused(AdmissionReason.FAILED)
            }
        }

    /**
     * Submit an explicitly prepared native edition through the existing
     * automatic queue. The opaque preview re-observes its original provider,
     * checks exact Room facts, and atomically admits only while both source
     * and Soulseek DOWNLOAD tickets plus the captured account generation
     * remain valid. The queue/engine retain all existing P/F/A3 gates.
     */
    suspend fun submitNativeEdition(
        context:Context,
        preview:com.music.aria.acquisition.a0.A0NativeEditionPreparation.Preview,
        userRequested:Boolean,
        sourceArtworkUrl:String? = null,
        collectionTarget:DownloadTarget? = null,
        onAdmissionRefused:((Enum<*>)->Unit)?=null,
    ):Result = withContext(Dispatchers.IO) {
        val app=context.applicationContext
        val scope=preview.diagnosticScope.takeIf { it>0 } ?:start(preview.trackCount)
        A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.SOURCE_SUBMIT,count=preview.trackCount)
        if(!userRequested || !A4AcquisitionAvailability.automatic) {
            refused(scope,if(!userRequested)AdmissionReason.REQUEST_NOT_EXPLICIT else AdmissionReason.BUILD_UNAVAILABLE)
            return@withContext Result.UNSUPPORTED
        }
        if(!AppSettings.downloadsAllowedNow) {
            refused(scope,AdmissionReason.NETWORK_RESTRICTED); return@withContext Result.NETWORK_RESTRICTED
        }
        try {
            val consentTicket=preview.expectedConsent ?:run {
                refused(scope,AdmissionReason.CONSENT_REVISION_REQUIRED); return@withContext Result.REFUSED
            }
            val accepted=preview.submitBound { entries,generation,sourceKey,evidenceTicket ->
                val queued=evidenceTicket!=null && Downloads.enqueueSoulseekAuto(app,entries,
                    sourceArtworkUrl=sourceArtworkUrl,
                    sourceBrowseId=sourceKey,
                    expectedDownloadGeneration=generation,
                    expectedConsent=consentTicket,
                    nativeEvidence=evidenceTicket,diagnosticScope=scope,
                    onAdmissionRefused=onAdmissionRefused)
                if (queued && collectionTarget != null) {
                    val requestedSongs=nativeCollectionSongs(
                        collectionTarget, entries, sourceArtworkUrl,
                    )
                    Downloads.rememberSoulseekCollection(collectionTarget,requestedSongs)
                }
                queued
            }
            if(accepted) { ready(scope); Result.QUEUED }
            else { refused(scope,AdmissionReason.NATIVE_SUBMIT_REFUSED); Result.REFUSED }
        }catch(cancelled:CancellationException) {
            refused(scope,AdmissionReason.PREPARATION_CANCELLED); throw cancelled
        } catch(error:Exception) {
            A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_REFUSED,
                A0AcquisitionDiagnostics.fault(error)); Result.REFUSED
        }
    }

    /** Read-only menu capability. Does not start discovery or a transfer. */
    suspend fun prepareCatalogRecording(context:Context,recordingMbid:String,trackMbid:String?=null,
        diagnosticScope:Int=0):
        A0MusicBrainzAcquisitionCatalogReader.PreparedTrack? = withContext(Dispatchers.IO) {
        val app=context.applicationContext
        fun report(reason:Enum<*>) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.CATALOG_PREPARE,reason)
        }
        if(!A4AcquisitionAvailability.automatic || !A0AndroidAutoConsent.enabled(app)) {
            report(if(!A4AcquisitionAvailability.automatic)AdmissionReason.BUILD_UNAVAILABLE else AdmissionReason.CONSENT_REQUIRED)
            return@withContext null
        }
        try {
            val result=withTimeoutOrNull(5_000L) {
                val quality=A0SoulseekQualityProfiles.snapshot(AppSettings.downloadQualityProfile.value,
                    AppSettings.downloadCustomOptions.value)
                val reader=A0MusicBrainzAcquisitionCatalogReader(CanonicalCatalogDatabase.get(app).catalogDao())
                val target=if(trackMbid==null) reader.prepareUniqueRecording(recordingMbid,quality)
                    else reader.prepareRecordingFromSlot(recordingMbid,trackMbid,quality)
                if(target==null) {
                    report(AdmissionReason.CATALOG_RECORDING_AMBIGUOUS_OR_MISSING)
                    return@withTimeoutOrNull null
                }
                val preflight=reader.preflight(listOf(target))
                report(preflight)
                target.takeIf { preflight==A0MusicBrainzAcquisitionCatalogReader.Preflight.READY }
            }
            if(result==null)report(AdmissionReason.CATALOG_PREPARATION_UNAVAILABLE)
            result
        }catch(e:CancellationException) { report(AdmissionReason.PREPARATION_CANCELLED); throw e }
        catch(error:Exception) { report(A0AcquisitionDiagnostics.fault(error)); null }
    }

    /** Called only by an explicit catalog download action. No legacy title
     * fallback if a once-valid canonical target became ambiguous or stale. */
    suspend fun submitCatalogRecording(context:Context,
        target:A0MusicBrainzAcquisitionCatalogReader.PreparedTrack,
        explicitTrackMbid:String?=null,
    ):Result {
        val scope=start()
        if(target.scope!=A0MusicBrainzAcquisitionCatalogReader.Scope.RECORDING_IN_RELEASE_CONTEXT ||
            !target.scopeMatchesIntent) {
            refused(scope,AdmissionReason.CATALOG_SCOPE_MISMATCH); return Result.UNSUPPORTED
        }
        if(!AppSettings.downloadsAllowedNow) {
            refused(scope,AdmissionReason.NETWORK_RESTRICTED); return Result.NETWORK_RESTRICTED
        }
        val mbid=target.intent.ids?.recordingMbid ?:run {
            refused(scope,AdmissionReason.INVALID_REQUEST); return Result.UNSUPPORTED
        }
        if(explicitTrackMbid!=null && !target.trackMbid.equals(explicitTrackMbid,ignoreCase=true)) {
            refused(scope,AdmissionReason.CATALOG_SLOT_CHANGED); return Result.REFUSED
        }
        val fresh=prepareCatalogRecording(context,mbid,explicitTrackMbid,diagnosticScope=scope) ?:run {
            refused(scope,AdmissionReason.CATALOG_PREPARATION_UNAVAILABLE); return Result.REFUSED
        }
        if(!target.matchesFresh(fresh)) {
            refused(scope,AdmissionReason.CATALOG_SLOT_CHANGED); return Result.REFUSED
        }
        val entry=SoulseekBatchPlan.fromPrepared(fresh) ?:run {
            refused(scope,AdmissionReason.CATALOG_ENTRY_INVALID); return Result.REFUSED
        }
        // Do not fabricate a source Song or mark the MBID as a verified local asset.
        return if(Downloads.enqueueSoulseekAuto(context,listOf(entry),diagnosticScope=scope)) {
            ready(scope); Result.QUEUED
        } else { refused(scope,AdmissionReason.QUEUE_REJECTED); Result.REFUSED }
    }

    fun submit(context:Context,requested:List<Song>,from:DownloadTarget?,playing:Song?=null):Result {
        val scope=start(requested.size)
        val pilot = A4AcquisitionAvailability.automatic
        // This synchronous entry has no canonical edition proof. Do not
        // discard a logical Recording/Release context to construct a legacy
        // artist/title request; the explicit catalog action must prepare it.
        if(SoulseekBatchPlan.requiresCanonicalPreparation(from?.id) ||
            requested.any { song ->
                SoulseekBatchPlan.requiresCanonicalPreparation(song.videoId) ||
                    SoulseekBatchPlan.requiresCanonicalPreparation(song.localUri) ||
                    SoulseekBatchPlan.requiresCanonicalPreparation(song.albumId)
            }) {
            refused(scope,AdmissionReason.CANONICAL_PREPARATION_REQUIRED)
            return Result.REFUSED
        }
        val validIds = requested.all {
            it.videoId.isNotBlank() && it.videoId.length <= 180 &&
                !it.videoId.any(Char::isISOControl)
        }
        val plan = if (!validIds || !pilot) null
        else if (requested.size > 1) {
            SoulseekBatchPlan.prepare(
                requested.map { track ->
                    SoulseekBatchPlan.SourceTrack(
                        trackId = track.videoId,
                        artist = track.artist,
                        title = track.title,
                        creditedArtists = track.artists.map { it.name },
                        album = track.albumName,
                        durationSeconds = SoulseekDownloadRouting.durationSeconds(track.durationText),
                    )
                },
                releaseTitle = from?.title,
                isRelease = from != null && !from.playlist,
                pilotAvailable = pilot,
                automatic = true,
            )
        } else requested.singleOrNull()?.let { song ->
            val query = SoulseekDownloadRouting.automaticQuery(
                artist = song.artist, title = song.title,
                pilotAvailable = pilot, creditedArtists = song.artists.map { it.name },
            )
            query?.let {
                listOf(SoulseekBatchPlan.Entry(
                    trackId = song.videoId,
                    query = it,
                    album = SoulseekDownloadRouting.automaticAlbumHint(
                        songAlbum = song.albumName,
                        playingAlbum = playing?.albumName,
                        targetAlbum = from?.title,
                        samePlayingTrack = playing?.videoId == song.videoId,
                        fromAlbum = from != null && !from.playlist,
                    ),
                    durationSeconds = SoulseekDownloadRouting.durationSeconds(song.durationText),
                ))
            }
        }
        return when {
            plan == null -> {
                refused(scope,if(pilot)AdmissionReason.INVALID_REQUEST else AdmissionReason.BUILD_UNAVAILABLE)
                Result.UNSUPPORTED
            }
            !AppSettings.downloadsAllowedNow -> {
                refused(scope,AdmissionReason.NETWORK_RESTRICTED); Result.NETWORK_RESTRICTED
            }
            !Downloads.enqueueSoulseekAuto(context, plan, requested,
                sourceArtworkUrl=from?.thumbnailUrl,diagnosticScope=scope) -> {
                refused(scope,AdmissionReason.QUEUE_REJECTED); Result.REFUSED
            }
            else -> {
                // The device shelf groups a release by the user's original ask.
                // Persist it at admission so partial A3 receipts are still
                // discoverable; savedReleases filters out slots without files.
                from?.let { Downloads.rememberSoulseekCollection(it, requested) }
                ready(scope)
                Result.QUEUED
            }
        }
    }
}
