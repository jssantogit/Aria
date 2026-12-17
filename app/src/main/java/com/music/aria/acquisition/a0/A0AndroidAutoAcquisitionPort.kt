package com.music.aria.acquisition.a0

import android.content.Context
import android.os.Looper
import com.music.aria.download.A3AndroidAcquisitionLedger
import com.music.aria.download.A3PublicationCommitFailure
import com.music.aria.download.Downloads
import com.music.aria.data.DebugLog as Log
import com.music.aria.data.model.Song
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.DownloadConversionFormat
import com.music.aria.data.settings.DownloadConversionOptions
import com.music.aria.download.A5PlatformAudioConversion
import com.music.aria.download.MediaTagger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Real Android receipt validation + transactional publication half of #184.
 * Used only by the explicitly opted-in devDebug foreground engine; production
 * flavors have no P/F route. The injected AuthenticatedTransport must create
 * a fresh bounded Soulseek P/F connection per candidate and close on cancel.
 *
 * Unlike a fake publication port, this uses actual Android MediaExtractor,
 * private scratch storage, A2 publication and the durable A3 journal.
 */
internal class A0AndroidAutoAcquisitionPort(
    context:Context,
    private val expectedGeneration:Long,
    private val transport:AuthenticatedTransport,
    private val jobId:String=UUID.randomUUID().toString(),
    private val reservedAutomatic:Boolean=false,
    private val sourceSong:Song?=null,
    private val diagnosticScope:Int=A0AcquisitionDiagnostics.newScope(),
    private val onTechnicalProbeFailure:
        (A0AndroidAudioTechnicalProbe.Failure)->Unit={},
    /** UI observation only; A3 state advances before this callback. */
    private val onTransferStarting:()->Unit={},
    private val canonicalPreflightCheck:()->A0AutoAcquisitionExecutor.CanonicalPreflight={
        A0AutoAcquisitionExecutor.CanonicalPreflight.LEGACY_UNVERIFIED
    },
    private val sourceEntry:com.music.aria.download.SoulseekBatchPlan.Entry?=null,
):A0AutoAcquisitionExecutor.Port {
    interface AuthenticatedTransport {
        fun receive(
            candidate:A0ObservedCandidateHandoff.Choice,
            scratchDirectory:File,
            isCancelled:()->Boolean,
        ):A0AutoAcquisitionExecutor.FetchResult
        fun cancel()
    }

    private val app=context.applicationContext
    /** Frozen with the acquisition worker so a mid-download settings edit cannot change its output. */
    private val conversionOptionsSnapshot=AppSettings.downloadConversionOptions.value
    private val job by lazy {
        A0AutoJobJournal(A3AndroidAcquisitionLedger.get(app),jobId,
            reservedAutomatic=reservedAutomatic)
    }
    private val closed=AtomicBoolean(false)
    private val metadataScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    @Volatile private var lyricsLookup:Deferred<com.music.aria.download.LyricsTag.Embeddable?>?=null
    private val scratchRoot by lazy {
        A0AutoScratchRecovery.privateDirectory(app.cacheDir)
    }

    private fun requireWorker() {
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "Soulseek auto job cannot run on Android main thread"
        }
    }
    private fun revoked(cancel:()->Boolean):Boolean =
        closed.get() || cancel() ||
            !SoulseekActiveSession.isDownloadSessionCurrent(expectedGeneration) ||
            Thread.currentThread().isInterrupted

    override fun canonicalPreflight():A0AutoAcquisitionExecutor.CanonicalPreflight =
        try {
            requireWorker()
            canonicalPreflightCheck()
        }catch(_:Exception) { A0AutoAcquisitionExecutor.CanonicalPreflight.UNAVAILABLE }

    private fun requireCanonicalCurrent() {
        val result=canonicalPreflight()
        if(result !in setOf(A0AutoAcquisitionExecutor.CanonicalPreflight.READY,
                A0AutoAcquisitionExecutor.CanonicalPreflight.LEGACY_UNVERIFIED))
            throw A0AutoAcquisitionExecutor.CanonicalPreflightRejected(result)
    }

    private fun privateReceipt(receipt:A0VerifiedByteStager.Receipt):Boolean =
        runCatching {
            val file=receipt.file
            file.isFile && !Files.isSymbolicLink(file.toPath()) &&
                file.canonicalFile.parentFile==scratchRoot &&
                file.length()==receipt.byteCount &&
                receipt.byteCount in A0ObservedTransferLimits.MIN_AUDIO_BYTES..
                    A0ObservedTransferLimits.MAX_AUDIO_BYTES
        }.getOrDefault(false)

    override fun diagnostic(
        stage:A0AutoAcquisitionExecutor.DiagnosticStage,
        reason:Enum<*>?,
    ) {
        A0AcquisitionDiagnostics.detail(diagnosticScope,A0AcquisitionDiagnostics.Phase.EXECUTOR_STAGE,
            stage=stage,reason=reason)
        runCatching {
            Log.d("BitChord","soulseek_auto_gate stage=${stage.name}" +
                " reason=${reason?.name ?: "NONE"} scope=$diagnosticScope")
        }
    }

    override fun diagnosticOutcome(
        status:A0AutoAcquisitionExecutor.Status,
        reason:A0AutoAcquisitionExecutor.Reason?,
        attempts:Int,
    ) {
        A0AcquisitionDiagnostics.detail(diagnosticScope,A0AcquisitionDiagnostics.Phase.EXECUTOR_OUTCOME,
            stage=status,reason=reason,count=attempts)
        runCatching {
            Log.d("BitChord","soulseek_auto_outcome scope=$diagnosticScope" +
                " status=${status.name}" +
                " reason=${reason?.name ?: "NONE"}" +
                " attempts=${attempts.coerceIn(0,3)}")
        }
    }

    override fun fetch(
        candidate:A0ObservedCandidateHandoff.Choice,
        isCancelled:()->Boolean,
    ):A0AutoAcquisitionExecutor.FetchResult {
        requireWorker()
        if(revoked(isCancelled))throw IOException("Soulseek auto session revoked")
        requireCanonicalCurrent()
        if(conversionOptionsSnapshot.enabled && lyricsLookup==null) {
            sourceSong?.let { track ->
                lyricsLookup=metadataScope.async {
                    com.music.aria.download.LyricsTag.forTrack(track)
                }
            }
        }
        A0AcquisitionDiagnostics.emit(diagnosticScope,
            A0AcquisitionDiagnostics.Phase.A3_FETCH)
        job.beginTransfer()
        try { onTransferStarting() }catch(_:Exception) {}
        // Recheck after the durable TRANSFERRING transition, immediately before
        // opening the peer stream. A stale request cannot spend peer bandwidth.
        requireCanonicalCurrent()
        val result=transport.receive(candidate,scratchRoot) { revoked(isCancelled) }
        if(result is A0AutoAcquisitionExecutor.FetchResult.Received) {
            val receipt=result.receipt
            if(!privateReceipt(receipt) || revoked(isCancelled)) {
                runCatching {receipt.file.delete()}
                throw IOException("Soulseek private receipt rejected")
            }
            try {
                job.staged()
                A0AcquisitionDiagnostics.emit(diagnosticScope,
                    A0AcquisitionDiagnostics.Phase.A3_STAGED)
            }catch(error:Exception) {
                runCatching {receipt.file.delete()}
                throw IOException("Soulseek durable staging failed",error)
            }
        }
        return result
    }

    override fun inspect(
        receipt:A0VerifiedByteStager.Receipt,
        expectedExtension:String,
        isCancelled:()->Boolean,
    ):A0AutoPostTransferTechnicalGate.Decoded? {
        requireWorker()
        A0AcquisitionDiagnostics.emit(diagnosticScope,
            A0AcquisitionDiagnostics.Phase.A3_INSPECT)
        val precheckFailure=when {
            revoked(isCancelled) ->
                A0AndroidAudioTechnicalProbe.Failure.SOURCE_CHANGED_OR_REVOKED
            !privateReceipt(receipt) ->
                A0AndroidAudioTechnicalProbe.Failure.INVALID_PRIVATE_SOURCE
            else -> null
        }
        if(precheckFailure!=null) {
            runCatching {onTechnicalProbeFailure(precheckFailure)}
            A0AcquisitionDiagnostics.emit(diagnosticScope,
                A0AcquisitionDiagnostics.Phase.PROBE_REJECT,precheckFailure)
            return null
        }
        return A0AndroidAudioTechnicalProbe.inspect(
            receipt.file,expectedExtension,diagnosticScope,
            onRefused=onTechnicalProbeFailure) { revoked(isCancelled) }
    }

    override fun publish(
        receipt:A0VerifiedByteStager.Receipt,
        safeName:String,
        isCancelled:()->Boolean,
    ):A0AutoAcquisitionExecutor.PublishResult {
        requireWorker()
        if(revoked(isCancelled) || !privateReceipt(receipt)) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.A3_RESULT,
                A0AcquisitionDiagnostics.AdmissionReason.AUTHORIZATION_REVOKED)
            return A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
        }
        A0AcquisitionDiagnostics.emit(diagnosticScope,
            A0AcquisitionDiagnostics.Phase.A3_PUBLISH)
        fun step(reason:A0AcquisitionDiagnostics.AdmissionReason) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.PUBLICATION_STEP,reason)
        }
        var destinationAttempted=false
        var preparedTags:com.music.aria.download.A4PrivateFlacTags.Prepared?=null
        var sourcePreparedTags:com.music.aria.download.A4PrivateFlacTags.Prepared?=null
        var convertedOutput:A5PlatformAudioConversion.Output?=null
        var rawConvertedFile:File?=null
        var conversionOptions:DownloadConversionOptions?=null
        var sourceStoragePlan:com.music.aria.download.A4CatalogStorageLayout.Plan?=null
        var originalCompanionPlan:com.music.aria.download.A4CatalogStorageLayout.Plan?=null
        var conversionArtwork:MediaTagger.Artwork?=null
        return try {
            requireCanonicalCurrent()
            val storage=sourceEntry?.takeIf { it.prepared!=null || it.nativeSlot!=null }?.let { entry ->
                val native=entry.nativeSlot
                val ids=entry.prepared?.intent?.ids
                val reference=if(native!=null) native.edition.reference(native.slot) else {
                    val db=com.music.aria.data.catalog.CanonicalCatalogDatabase.get(app)
                    kotlinx.coroutines.runBlocking {
                        kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                            com.music.aria.download.A4CatalogAcquisitionReferences.read(db,entry)
                        }
                    } ?:run {
                        step(A0AcquisitionDiagnostics.AdmissionReason.REFERENCE_UNAVAILABLE)
                        throw IOException("A4 catalog reference unavailable")
                    }
                }
                step(A0AcquisitionDiagnostics.AdmissionReason.REFERENCE_READY)
                val tags=A0V2AndroidReceivedTagProbe.read(receipt) { revoked(isCancelled) }
                val embedded=runCatching {
                    receipt.file.inputStream().use(com.music.aria.data.catalog.LocalEmbeddedTagParser::readStream)
                }.getOrNull()
                if(revoked(isCancelled))throw IOException("A4 publication cancelled")
                val conflicts=com.music.aria.download.A4CatalogReceiptCompatibility.conflicts(reference,
                        ids?.recordingMbid,tags,embedded?.recordingMbids.orEmpty(),
                        expectedIsrc=native?.slot?.isrc,embeddedIsrcs=embedded?.isrcs.orEmpty(),
                        exactSourceEdition=native!=null || entry.directMusicBrainzSource)
                if(conflicts.isNotEmpty()) {
                    conflicts.forEach { conflict ->
                        A0AcquisitionDiagnostics.detail(diagnosticScope,A0AcquisitionDiagnostics.Phase.PUBLICATION_STEP,
                            stage=A0AcquisitionDiagnostics.AdmissionReason.TAG_CONFLICT,reason=conflict)
                    }
                    throw IOException("A4 received audio contradicts catalog reference")
                }
                val releaseId=native?.edition?.key ?:checkNotNull(ids?.releaseMbid)
                val existing=com.music.aria.download.A4CatalogReleaseFolders.existing(app,releaseId)
                val classified=if(existing!=null || native!=null) reference else kotlinx.coroutines.runBlocking {
                    val hint=com.music.aria.download.A4AcquiredRequestHint.from(entry)
                        ?:throw IOException("A4 catalog request not available")
                    com.music.aria.download.A4CatalogAcquisitionReferences.classify(reference,hint)
                }
                if(revoked(isCancelled))throw IOException("A4 publication cancelled")
                val assigned=com.music.aria.download.A4CatalogReleaseFolders.assigned(app,releaseId,classified)
                step(A0AcquisitionDiagnostics.AdmissionReason.FOLDER_ASSIGNED)
                val finalReference=assigned.applyTo(classified)
                val remembered=if(native!=null)
                    com.music.aria.download.A4AcquiredNativeRequestHints.remember(app,jobId,entry,finalReference)
                else com.music.aria.download.A4AcquiredRequestHints.remember(app,jobId,entry,finalReference)
                if(!remembered) {
                    step(A0AcquisitionDiagnostics.AdmissionReason.HINT_WRITE_FAILED)
                    throw IOException("A4 catalog publication reference not durable")
                }
                val extension=safeName.substringAfterLast('.')
                conversionArtwork=sourceSong?.let { source ->
                    source.copy(
                        title=finalReference.title,
                        artist=finalReference.artist,
                        albumName=finalReference.album,
                        thumbnailUrl=finalReference.artworkUri ?: source.thumbnailUrl,
                    )
                }?.let { track -> runCatching { MediaTagger.artworkFor(app,track) }.getOrNull() }
                    ?:runCatching {
                        com.music.aria.download.A5SourceMediaMetadata.artwork(receipt.file)
                    }.getOrNull()
                preparedTags=when {
                    extension.equals("flac",true) -> com.music.aria.download.A4PrivateFlacTags.prepare(
                        receipt,extension,finalReference,conversionArtwork?.bytes,
                        conversionArtwork?.mime) { revoked(isCancelled) }
                    extension.equals("mp3",true) -> com.music.aria.download.A4PrivateMp3Tags.prepare(
                        receipt,extension,finalReference,conversionArtwork?.bytes,
                        conversionArtwork?.mime) { revoked(isCancelled) }
                    extension.equals("ogg",true) || extension.equals("opus",true) ->
                        com.music.aria.download.A4PrivateOggTags.prepare(
                            receipt,extension,finalReference,conversionArtwork?.bytes,
                            conversionArtwork?.mime) { revoked(isCancelled) }
                    extension.equals("wav",true) -> com.music.aria.download.A4PrivateWaveTags.prepare(
                        receipt,extension,finalReference) { revoked(isCancelled) }
                    // ADTS AAC has no interoperable embedded metadata container
                    // in this route; keep the received bytes and catalog overlay.
                    else -> null
                }
                step(if(preparedTags!=null) A0AcquisitionDiagnostics.AdmissionReason.TAGS_PREPARED
                    else A0AcquisitionDiagnostics.AdmissionReason.ORIGINAL_BYTES)
                Log.d("BitChord","a4_physical_tags scope=$diagnosticScope result="+
                    (if(preparedTags!=null) "prepared_"+extension.lowercase(java.util.Locale.ROOT) else "original_bytes"))
                sourcePreparedTags=preparedTags
                sourceStoragePlan=com.music.aria.download.A4CatalogStorageLayout.plan(finalReference.releaseLayout(),
                    finalReference.title,finalReference.track,finalReference.disc,
                    extension,assigned.directories)
                originalCompanionPlan=com.music.aria.download.A4CatalogStorageLayout.plan(
                    finalReference.releaseLayout(),"${finalReference.title} (Original)",
                    finalReference.track,finalReference.disc,extension,assigned.directories)
                val options=conversionOptionsSnapshot
                conversionOptions=options
                val sourceIsLossless=extension.equals("flac",true) || extension.equals("wav",true)
                val sourceLyrics=if(options.enabled && sourceIsLossless) runCatching {
                    com.music.aria.download.A5SourceMediaMetadata.embeddedLyrics(
                        sourcePreparedTags?.file ?: receipt.file)
                }.getOrNull() else null
                if(options.enabled && sourceIsLossless) {
                    val fetchedLyrics=runCatching {
                        runBlocking { withTimeoutOrNull(30_500L) { lyricsLookup?.await() } }
                    }.getOrNull()
                    val conversionLyrics=fetchedLyrics ?: sourceLyrics
                    val conversionSource=if(extension.equals("flac",true))
                        A0AcquisitionDiagnostics.ConversionSource.FLAC
                    else A0AcquisitionDiagnostics.ConversionSource.PCM_WAV
                    val coverState=when {
                        finalReference.artworkUri!=null && conversionArtwork==null ->
                            A0AcquisitionDiagnostics.ConversionCover.REQUIRED_MISSING
                        conversionArtwork!=null -> A0AcquisitionDiagnostics.ConversionCover.PRESENT
                        else -> A0AcquisitionDiagnostics.ConversionCover.OPTIONAL_MISSING
                    }
                    if(options.format !in A5PlatformAudioConversion.availableFormats()) {
                        step(A0AcquisitionDiagnostics.AdmissionReason.CONVERSION_FALLBACK)
                        A0AcquisitionDiagnostics.conversion(diagnosticScope,
                            A5PlatformAudioConversion.Stage.STARTED,options.format,conversionSource,
                            options.bitrateKbps,cover=coverState,
                            reason=A0AcquisitionDiagnostics.ConversionFallbackReason.ENCODER_UNAVAILABLE)
                        return@let sourceStoragePlan
                    }
                    var conversionStage=A5PlatformAudioConversion.Stage.STARTED
                    try {
                        if(coverState==A0AcquisitionDiagnostics.ConversionCover.REQUIRED_MISSING)
                            throw IOException("Canonical cover artwork unavailable for conversion")
                        val conversionStartedAt=android.os.SystemClock.elapsedRealtime()
                        A0AcquisitionDiagnostics.conversion(diagnosticScope,conversionStage,
                            options.format,conversionSource,options.bitrateKbps,
                            elapsedMillis=0L,cover=coverState)
                        val raw=A5PlatformAudioConversion.convert(
                            sourcePreparedTags?.file ?: receipt.file,receipt.file.parentFile,
                            options.format,options.bitrateKbps,
                            onStage={ stage,elapsed ->
                                conversionStage=stage
                                A0AcquisitionDiagnostics.conversion(diagnosticScope,stage,
                                    options.format,conversionSource,options.bitrateKbps,
                                    elapsedMillis=elapsed,cover=coverState)
                            }) { revoked(isCancelled) }
                        rawConvertedFile=raw.file
                        val tagged=A5PlatformAudioConversion.tag(
                            raw,options.format,finalReference,conversionArtwork,
                            lyrics=conversionLyrics,
                            onStage={ stage,elapsed ->
                                conversionStage=stage
                                A0AcquisitionDiagnostics.conversion(diagnosticScope,stage,
                                    options.format,conversionSource,options.bitrateKbps,
                                    elapsedMillis=elapsed,bytes=raw.bytes,cover=coverState)
                            }) { revoked(isCancelled) }
                        conversionStage=A5PlatformAudioConversion.Stage.TAGGED
                        A0AcquisitionDiagnostics.conversion(diagnosticScope,conversionStage,
                            options.format,conversionSource,options.bitrateKbps,
                            elapsedMillis=android.os.SystemClock.elapsedRealtime()-conversionStartedAt,
                            bytes=tagged.bytes,cover=coverState)
                        if(tagged.file!=raw.file)raw.file.delete()
                        rawConvertedFile=null
                        convertedOutput=tagged
                        preparedTags=com.music.aria.download.A4PrivateFlacTags.Prepared(
                            tagged.file,tagged.bytes,tagged.sha256)
                        step(A0AcquisitionDiagnostics.AdmissionReason.TAGS_PREPARED)
                        com.music.aria.download.A4CatalogStorageLayout.plan(finalReference.releaseLayout(),
                            finalReference.title,finalReference.track,finalReference.disc,
                            tagged.extension,assigned.directories)
                    } catch(error:Exception) {
                        if(error is InterruptedException)throw error
                        convertedOutput?.file?.delete()
                        convertedOutput=null
                        rawConvertedFile?.delete()
                        rawConvertedFile=null
                        preparedTags=sourcePreparedTags
                        step(A0AcquisitionDiagnostics.AdmissionReason.CONVERSION_FALLBACK)
                        A0AcquisitionDiagnostics.conversion(diagnosticScope,conversionStage,
                            options.format,conversionSource,options.bitrateKbps,
                            cover=coverState,
                            reason=A0AcquisitionDiagnostics.ConversionFallbackReason.TRANSCODE_OR_TAGGING_FAILED)
                        A0AcquisitionDiagnostics.detail(diagnosticScope,
                            A0AcquisitionDiagnostics.Phase.PUBLICATION_STEP,
                            stage=A0AcquisitionDiagnostics.AdmissionReason.CONVERSION_FALLBACK,
                            reason=A0AcquisitionDiagnostics.ConversionFallbackReason.TRANSCODE_OR_TAGGING_FAILED)
                        Log.w("BitChord","A5 conversion failed; lossless source retained")
                        sourceStoragePlan
                    }
                } else {
                    com.music.aria.download.A4CatalogStorageLayout.plan(finalReference.releaseLayout(),
                        finalReference.title,finalReference.track,finalReference.disc,
                        extension,assigned.directories)
                }
            }
            // Explicit non-catalog requests still receive a structured
            // destination. Their own display context is not a provider ID.
            var finalStorage=storage ?:sourceEntry?.let { entry ->
                com.music.aria.download.A4UnresolvedStoragePlan.from(entry,sourceSong,
                    safeName.substringAfterLast('.'))
            } ?:throw IOException("A4 missing explicit storage context")
            if(convertedOutput!=null && conversionOptions?.keepOriginal==true) {
                val originalPlan=originalCompanionPlan
                    ?:throw IOException("A5 source destination plan unavailable")
                val originalFile=sourcePreparedTags?.file ?:receipt.file
                val originalBytes=sourcePreparedTags?.byteCount ?:receipt.byteCount
                val originalDigest=sourcePreparedTags?.sha256Hex ?:receipt.sha256Hex
                try {
                    A3AndroidAcquisitionLedger.publishOriginalCompanion(
                        context=app,parentJobId=jobId,privateFile=originalFile,
                        safeName=originalPlan.fileName,byteCount=originalBytes,
                        observedDigest=originalDigest,
                        commitGuard={ commit ->
                            requireCanonicalCurrent()
                            if(revoked(isCancelled))throw IOException("Soulseek auto publication revoked")
                            SoulseekActiveSession.commitIfCurrent(expectedGeneration) {
                                if(revoked(isCancelled))throw IOException("Soulseek auto publication revoked")
                                commit()
                            }
                        },
                        isCancelled={revoked(isCancelled)},
                        directories=originalPlan.directories,
                    )
                    step(A0AcquisitionDiagnostics.AdmissionReason.ORIGINAL_PRESERVED)
                } catch(_:A3PublicationCommitFailure.RolledBack) {
                    // The auxiliary copy was positively removed. Keep the
                    // original as the primary publication if it cannot be kept separately.
                    convertedOutput?.file?.delete()
                    convertedOutput=null
                    preparedTags=sourcePreparedTags
                    finalStorage=originalPlan
                    step(A0AcquisitionDiagnostics.AdmissionReason.CONVERSION_FALLBACK)
                    A0AcquisitionDiagnostics.detail(diagnosticScope,
                        A0AcquisitionDiagnostics.Phase.PUBLICATION_STEP,
                        stage=A0AcquisitionDiagnostics.AdmissionReason.CONVERSION_FALLBACK,
                        reason=A0AcquisitionDiagnostics.ConversionFallbackReason.ORIGINAL_PRESERVATION_FAILED)
                }
            }
            if(revoked(isCancelled))throw IOException("A4 publication cancelled")
            requireCanonicalCurrent()
            val derived=preparedTags
            step(A0AcquisitionDiagnostics.AdmissionReason.DESTINATION_START)
            destinationAttempted=true
            val published=A3AndroidAcquisitionLedger.publishStaged(
                context=app,jobId=jobId,
                privateFile=derived?.file ?:receipt.file,safeName=finalStorage.fileName,
                directories=finalStorage.directories,
                byteCount=derived?.byteCount ?:receipt.byteCount,
                observedDigest=derived?.sha256Hex ?:receipt.sha256Hex,
                isCancelled={revoked(isCancelled)},
                commitGuard={ commit ->
                    // A2 may take time copying into MediaStore. Re-read the
                    // canonical slot and request authority after the copy,
                    // before A3 claims AVAILABLE. Keep Room I/O outside the
                    // session-generation monitor; recheck revocation inside it.
                    requireCanonicalCurrent()
                    if(revoked(isCancelled))
                        throw IOException("Soulseek auto publication revoked")
                    SoulseekActiveSession.commitIfCurrent(expectedGeneration) {
                        if(revoked(isCancelled))
                            throw IOException("Soulseek auto publication revoked")
                        commit()
                    }
                }
            )
            step(A0AcquisitionDiagnostics.AdmissionReason.DESTINATION_DURABLE)
            // Index the already-committed A3 MediaStore URI in the same
            // library used by ordinary downloads. A failed UI-index update
            // cannot roll back a successful publication or authorize
            // a second peer transfer.
            sourceSong?.let { song ->
                runCatching { Downloads.rememberSoulseekPublished(song,published) }
                    .onSuccess {
                        A0AcquisitionDiagnostics.detail(diagnosticScope,
                            A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
                            stage=A0AcquisitionDiagnostics.LibraryIndexStage.DOWNLOADS_MAP_UPDATED)
                    }
                    .onFailure { error ->
                        step(A0AcquisitionDiagnostics.AdmissionReason.INDEX_FAILED)
                        A0AcquisitionDiagnostics.detail(diagnosticScope,
                            A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
                            stage=A0AcquisitionDiagnostics.LibraryIndexStage.FAILED,
                            reason=A0AcquisitionDiagnostics.fault(error))
                        android.util.Log.e("BitChord",
                            "A3 published audio, but Downloads index failed")
                    }
            }
            runCatching { com.music.aria.data.catalog.UnifiedLocalCatalogIndex.requestAcquisitionRefresh(app) }
                .onSuccess {
                    step(A0AcquisitionDiagnostics.AdmissionReason.INDEX_REQUESTED)
                    A0AcquisitionDiagnostics.detail(diagnosticScope,
                        A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
                        stage=A0AcquisitionDiagnostics.LibraryIndexStage.REFRESH_REQUESTED)
                }
                .onFailure { error ->
                    step(A0AcquisitionDiagnostics.AdmissionReason.INDEX_FAILED)
                    A0AcquisitionDiagnostics.detail(diagnosticScope,
                        A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
                        stage=A0AcquisitionDiagnostics.LibraryIndexStage.FAILED,
                        reason=A0AcquisitionDiagnostics.fault(error))
                }
            A0AcquisitionDiagnostics.emit(diagnosticScope,
                A0AcquisitionDiagnostics.Phase.A3_RESULT,
                A0AutoAcquisitionExecutor.PublishResult.DURABLE)
            A0AutoAcquisitionExecutor.PublishResult.DURABLE
        }catch(error:A3PublicationCommitFailure.RolledBack) {
            job.markRolledBack()
            if(error.cause is A0AutoAcquisitionExecutor.CanonicalPreflightRejected) {
                A0AcquisitionDiagnostics.emit(diagnosticScope,
                    A0AcquisitionDiagnostics.Phase.A3_RESULT,
                    A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED)
                A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED
            } else {
                A0AcquisitionDiagnostics.emit(diagnosticScope,
                    A0AcquisitionDiagnostics.Phase.A3_RESULT,
                    A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK)
                A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
            }
        }catch(_:A0AutoAcquisitionExecutor.CanonicalPreflightRejected) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,
                A0AcquisitionDiagnostics.Phase.A3_RESULT,
                A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED)
            A0AutoAcquisitionExecutor.PublishResult.CANONICAL_REJECTED
        }catch(_:A3PublicationCommitFailure.ReconciliationRequired) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,
                A0AcquisitionDiagnostics.Phase.A3_RESULT,
                A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN)
            job.markUncertain()
            A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN
        }catch(error:Exception) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,
                A0AcquisitionDiagnostics.Phase.A3_RESULT,
                A0AcquisitionDiagnostics.fault(error))
            if(!destinationAttempted) {
                // A rejected tag or unavailable reference occurred while
                // still in private staging; no public destination exists.
                job.markRolledBack()
                A0AutoAcquisitionExecutor.PublishResult.ROLLED_BACK
            } else {
                // A3 may have made a provider row visible before failure;
                // without confirmed rollback, never permit silent re-download.
                job.markUncertain()
                A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN
            }
        }finally {
            rawConvertedFile?.let { if(!it.delete()) Log.d("BitChord","a5_private_raw_cleanup_pending") }
            sourcePreparedTags?.file?.takeIf { it!=receipt.file }?.let {
                if(!it.delete()) Log.d("BitChord","a4_private_source_cleanup_pending")
            }
            // A3 owns only the published URI. The derivative never survives
            // a normal return; cold-start scratch recovery covers process death.
            preparedTags?.file?.let { file ->
                if(!file.delete()) Log.d("BitChord","a4_private_tag_cleanup_pending")
            }
        }
    }

    override fun cleanup(receipt:A0VerifiedByteStager.Receipt) {
        requireWorker()
        A0AcquisitionDiagnostics.emit(diagnosticScope,
            A0AcquisitionDiagnostics.Phase.A3_CLEANUP)
        if(!privateReceipt(receipt) || !receipt.file.delete())
            throw IOException("Soulseek private receipt cleanup failed")
    }

    override fun finish() {
        if(!closed.compareAndSet(false,true))return
        metadataScope.cancel()
        try {transport.cancel()}finally{job.finish()}
    }
}
