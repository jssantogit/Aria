package com.music.aria.acquisition.a0

import com.music.aria.data.DebugLog as Log
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded, anonymous, process-local correlation for acquisition failures.
 * Never takes path, peer, query, filename, socket address, exception message,
 * stack trace, secret, URI, or raw dynamic user text.
 */
internal object A0AcquisitionDiagnostics {
    private val next=AtomicInteger(0)
    fun newScope():Int=next.updateAndGet { if(it==Int.MAX_VALUE)1 else it+1 }

    enum class Fault {
        PEER_ADDRESS, TIMEOUT, CONNECT, EOF, SOCKET, CANCELLED,
        IO, STATE, SECURITY, ARGUMENT, PROTOCOL, OTHER,
    }
    enum class Phase {
        SEARCH_START, SEARCH_LOGIN_STAGE, SEARCH_LOGIN_OK, SEARCH_READER_READY,
        SEARCH_RECOVERY_SENT, SEARCH_STOP, SEARCH_EXCEPTION,
        TRANSPORT_START, TRANSPORT_LOGIN_STAGE, TRANSPORT_LOGIN_OK, TRANSPORT_PEER_PHASE,
        TRANSPORT_RECEIPT, TRANSPORT_FAILURE, TRANSPORT_CLOSE,
        REVIEW_START, REVIEW_STAGE, REVIEW_EXCEPTION,
        ENGINE_REFUSAL, ENGINE_STAGE,
        PROBE_START, PROBE_REJECT, PROBE_ACCEPT,
        A3_FETCH, A3_STAGED, A3_INSPECT, A3_PUBLISH,
        A3_RESULT, A3_CLEANUP, V2_SHADOW,
        ACTION_START, ACTION_REFUSED, ACTION_READY, QUEUE_START, QUEUE_REFUSED, QUEUE_ACCEPTED,
        WORKER_START, WORKER_REFUSED, SLOT_DECISION, SLOT_SETTLED, BATCH_RESULT,
        SOURCE_READ_START, SOURCE_READ_RESULT, SOURCE_REFRESH, SOURCE_SUBMIT,
        CATALOG_PREPARE, QUEUE_REMOVED, WORKER_CLAIMED, WORKER_END,
        RESERVATION_START, RESERVATION_RESULT, SEARCH_RESULT, SLOT_SEARCH, SLOT_TRANSFER,
        SLOT_COHESION, SLOT_CACHE, EXECUTOR_STAGE, EXECUTOR_OUTCOME,
        PUBLICATION_STEP, LIBRARY_STEP, SCOPE_LINK, RECEIPT_LINK, CONVERSION_STAGE,
    }

    enum class AdmissionReason {
        BUILD_UNAVAILABLE, REQUEST_NOT_EXPLICIT, CONSENT_REQUIRED, NETWORK_RESTRICTED,
        INVALID_NATIVE_ROUTE, PROVIDER_GATE_MISSING, DOWNLOAD_PERMISSION_REQUIRED,
        NATIVE_PREPARATION_UNAVAILABLE, CATALOG_PREPARATION_UNAVAILABLE,
        CATALOG_SCOPE_MISMATCH, CATALOG_SLOT_CHANGED, CATALOG_ENTRY_INVALID,
        CANONICAL_PREPARATION_REQUIRED, INVALID_REQUEST,
        SOURCE_IDENTITY_MISMATCH, NATIVE_EDITION_ROUTE_MISMATCH, NATIVE_EVIDENCE_REQUIRED,
        CONSENT_REVISION_REQUIRED, QUALITY_PROFILE_INVALID, CANONICAL_QUALITY_CHANGED,
        MANUAL_REVIEW_ACTIVE, NATIVE_EDITION_ALREADY_ACTIVE, DUPLICATE_OR_CAPACITY,
        SERVICE_START_REJECTED, NATIVE_SUBMIT_REFUSED, QUEUE_REJECTED,
        SOURCE_PROVIDER_DISABLED, SOURCE_READ_FAILED, SOURCE_WRONG_RESPONSE,
        SOURCE_INCOMPLETE, SOURCE_CHANGED, SOURCE_INVALID_SLOT, SOURCE_READY,
        PREPARATION_TIMEOUT, PREPARATION_CANCELLED, CATALOG_RECORDING_AMBIGUOUS_OR_MISSING,
        CATALOG_RELEASE_MISSING, CATALOG_PREFLIGHT_FAILED, READY, CANCELLED, FAILED,
        AUTHORIZATION_REVOKED, TAG_CONFLICT, REFERENCE_UNAVAILABLE, HINT_WRITE_FAILED,
        FOLDER_ASSIGNED, REFERENCE_READY, TAGS_PREPARED, ORIGINAL_BYTES, DESTINATION_START,
        DESTINATION_DURABLE, INDEX_REQUESTED, INDEX_FAILED, INDEX_OVERLAY_APPLIED,
        INDEX_RECEIPT_REJECTED, NATIVE_ALIAS_SAVED, NATIVE_ALIAS_REJECTED,
        WORKER_FINISHED, DUPLICATE_RESERVATION, INDEX_SNAPSHOT_UNAVAILABLE,
        INDEX_HINT_UNAVAILABLE, INDEX_RECEIPT_VERIFIED, CATALOG_ALIAS_SAVED, CATALOG_ALIAS_REJECTED,
        CONVERSION_FALLBACK, ORIGINAL_PRESERVED,
    }

    /** Bounded reason codes for conversion fallback; never export exception text. */
    enum class ConversionFallbackReason {
        ENCODER_UNAVAILABLE, TRANSCODE_OR_TAGGING_FAILED, ORIGINAL_PRESERVATION_FAILED,
    }

    private fun export(phase:Phase,metadata:Map<String,String>) {
        // The exported ZIP is a separate sink from Android logcat. Keep the
        // same anonymous typed fields, never pass an exception or raw text.
        runCatching {
            Diagnostics.event(DiagnosticCategory.APP,"soulseek_acquisition_v1",
                metadata=mapOf("phase" to phase.name)+metadata)
        }
    }

    /** Explicit parent link, independent of thread, timestamp or coroutine scheduling. */
    fun childScope(parent:Int,slot:Int=-1):Int=newScope().also { child ->
        if(parent>0) export(Phase.SCOPE_LINK,mapOf(
            "scope" to child.toString(),"parent_scope" to parent.toString(),
            "slot" to slot.coerceIn(-1,500).toString()))
    }

    /** Typed detail fields only; no arbitrary text or peer identifiers. */
    fun detail(scope:Int,phase:Phase,stage:Enum<*>?=null,reason:Enum<*>?=null,
        slot:Int=-1,count:Int=-1,otherCount:Int=-1) {
        if(scope<=0)return
        export(phase,mapOf("scope" to scope.toString(),"stage" to (stage?.name ?: "NONE"),
            "reason" to (reason?.name ?: "NONE"),"slot" to slot.coerceIn(-1,500).toString(),
            "count" to count.coerceIn(-1,100_000).toString(),
            "other_count" to otherCount.coerceIn(-1,100_000).toString()))
    }

    /** Search/selection funnel only; fields are enum names and bounded counts. */
    fun candidateDecision(
        scope:Int,slot:Int,decision:A0AutoCandidateSelectionPolicy.Decision,
    ) {
        if(scope<=0)return
        val metadata=mapOf(
            "phase" to Phase.SLOT_DECISION.name,
            "scope" to scope.toString(),
            "slot" to slot.coerceIn(-1,500).toString(),
            "stage" to decision.status.name,
            "reason" to (decision.reason?.name ?: "NONE"),
            "examined" to decision.examined.coerceIn(0,512).toString(),
            "eligible" to decision.eligible.coerceIn(0,512).toString(),
            "rank_rejected" to decision.funnel.rankRejected.coerceIn(0,512).toString(),
            "preflight_rejected" to decision.funnel.preflightRejected.coerceIn(0,512).toString(),
            "album_rejected" to decision.funnel.albumRejected.coerceIn(0,512).toString(),
            "quality_rejected" to decision.funnel.qualityRejected.coerceIn(0,512).toString(),
            "rejection_summary" to decision.rejectionDetails.summary().take(2_048),
        )
        export(Phase.SLOT_DECISION,metadata)
    }

    /** Search funnel metrics are aggregate counters; no candidate identity or sample text is accepted. */
    fun searchFunnel(scope:Int,slot:Int,responses:Int,publicFiles:Int,validBeforeLimit:Int,
        titleMatched:Int,uniqueAdmitted:Int,unsupportedFormat:Int,titleFiltered:Int,
        truncatedSlots:Int,shadowDropped:Int):Map<String,String> {
        if(scope<=0)return emptyMap()
        val values=linkedMapOf(
            "scope" to scope,
            "slot" to slot,
            "responses" to responses,
            "public_files" to publicFiles,
            "valid_before_limit" to validBeforeLimit,
            "title_matched" to titleMatched,
            "unique_admitted" to uniqueAdmitted,
            "unsupported_format" to unsupportedFormat,
            "title_filtered" to titleFiltered,
            "truncated_slots" to truncatedSlots,
            "shadow_dropped" to shadowDropped,
        ).mapValues { (key,value) ->
            value.coerceIn(if(key=="slot") -1 else 0,100_000).toString()
        }
        export(Phase.SEARCH_RESULT,values)
        return values
    }

    enum class ConversionCover { PRESENT, OPTIONAL_MISSING, REQUIRED_MISSING, UNKNOWN }
    enum class ConversionSource { FLAC, PCM_WAV }
    enum class LibraryIndexStage { DOWNLOADS_MAP_UPDATED, REFRESH_REQUESTED, FAILED }
    /** Conversion milestones contain only enums and bounded numeric values. */
    fun conversion(scope:Int,stage:Enum<*>,format:Enum<*>,source:Enum<*>,
        bitrateKbps:Int,elapsedMillis:Long=-1L,bytes:Long=-1L,
        cover:ConversionCover=ConversionCover.UNKNOWN,reason:Enum<*>?=null):Map<String,String> {
        if(scope<=0)return emptyMap()
        val values=mapOf(
            "scope" to scope.toString(),
            "stage" to stage.name.take(48),
            "format" to format.name.take(32),
            "source" to source.name.take(16),
            "bitrate_kbps" to bitrateKbps.coerceIn(0,1024).toString(),
            "elapsed_ms" to elapsedMillis.coerceIn(-1L,86_400_000L).toString(),
            "bytes" to bytes.coerceIn(-1L,1_099_511_627_776L).toString(),
            "cover" to cover.name,
            "reason" to (reason?.name?.take(48) ?: "NONE"),
        )
        export(Phase.CONVERSION_STAGE,values)
        return values
    }

    /** Only random A3 job UUIDs are eligible; never hash a catalog ID, path or peer.
     * The anonymous receipt key survives process restart and joins the actual
     * library ingestion event with the transfer that produced it.
     */
    internal fun receiptReference(jobId:String):String? {
        if(!Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(jobId))
            return null
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(("aria-acquisition-diagnostic-v1:"+jobId).toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun receipt(scope:Int,jobId:String,phase:Phase,reason:Enum<*>?=null,slot:Int=-1) {
        runCatching {
            val ref=receiptReference(jobId) ?:return
            export(phase,mapOf("scope" to scope.coerceAtLeast(0).toString(),
                "receipt_ref" to ref,"reason" to (reason?.name ?: "NONE"),
                "slot" to slot.coerceIn(-1,500).toString()))
        }
    }

    private fun directFault(error:Throwable):Fault=when(error) {
        is A0ServerAssociatedTransfer.PeerAddressFailure -> Fault.PEER_ADDRESS
        is CancellationException, is InterruptedException -> Fault.CANCELLED
        is SocketTimeoutException -> Fault.TIMEOUT
        is ConnectException -> Fault.CONNECT
        is EOFException -> Fault.EOF
        is SocketException -> Fault.SOCKET
        is SecurityException -> Fault.SECURITY
        is IllegalStateException -> Fault.STATE
        is IllegalArgumentException -> Fault.ARGUMENT
        is IOException -> Fault.IO
        else -> Fault.OTHER
    }

    /** Network errors are often wrapped as IOException by the transfer port.
     * Inspect at most four causal links, never log throwable messages or
     * stack traces; preserve the first specific typed diagnosis. */
    fun fault(error:Throwable):Fault {
        var cursor:Throwable?=error
        var fallback=Fault.OTHER
        repeat(4) {
            val current=cursor ?: return fallback
            val classified=directFault(current)
            if(classified!=Fault.IO && classified!=Fault.OTHER)
                return classified
            if(classified==Fault.IO)fallback=Fault.IO
            val next=current.cause
            if(next===current)return fallback
            cursor=next
        }
        return fallback
    }

    /** Aggregate-only live comparison. Never logs peer, path, filename or claims. */
    fun emitV2Shadow(scope:Int,slot:Int,report:A0V2ShadowComparison.Report) {
        if(scope<=0)return
        export(Phase.V2_SHADOW,mapOf(
            "scope" to scope.toString(),
            "slot" to slot.coerceIn(0,500).toString(),
            "status" to report.status.name,
            "reason" to (report.reason?.name ?: "NONE"),
            "offers" to report.offerCount.coerceIn(0,512).toString(),
            "eligible" to report.eligibleCount.coerceIn(0,512).toString(),
            "agreement" to report.agreement.name,
        ))
        runCatching {
            Log.d("BitChord",
                "soulseek_trace scope=$scope phase=V2_SHADOW" +
                " v1_status=${report.v1Status.name}" +
                " v1_reason=${report.v1Reason?.name ?: "NONE"}" +
                " status=${report.status.name}" +
                " reason=${report.reason?.name ?: "NONE"}" +
                " offers=${report.offerCount.coerceIn(0,512)}" +
                " candidates=${report.candidateCount.coerceIn(0,512)}" +
                " eligible=${report.eligibleCount.coerceIn(0,512)}" +
                " conflicts=${report.conflictCount.coerceIn(0,512)}" +
                " unknown=${report.unknownCount.coerceIn(0,512)}" +
                " recovery=${report.recoveryCount.coerceIn(0,3)}" +
                " v1_index=${report.v1PreferredIndex?.coerceIn(0,511) ?: -1}" +
                " v1_alternatives=${report.v1AlternativeCount.coerceIn(0,512)}" +
                " v2_index=${report.v2SelectedIndex?.coerceIn(0,511) ?: -1}" +
                " agreement=${report.agreement.name}" +
                " alternative_encode=${report.alternativeEncode}" +
                " incomplete=${report.sampleIncomplete}" +
                " slot=${slot.coerceIn(0,500)}")
        }
    }

    /** The callback can run in a network worker; no exception can block P/F. */
    fun emit(
        scope:Int,
        phase:Phase,
        reason:Enum<*>?=null,
        elapsedMillis:Long=-1L,
        count:Int=-1,
        slot:Int=-1,
    ) {
        if(scope<=0)return
        export(phase,mapOf(
            "scope" to scope.toString(),
            "reason" to (reason?.name ?: "NONE"),
            "elapsed_ms" to elapsedMillis.coerceIn(-1L,600_000L).toString(),
            "count" to count.coerceIn(-1,100_000).toString(),
            "slot" to slot.coerceIn(-1,500).toString(),
        ))
        runCatching {
            Log.d("BitChord",
                "soulseek_trace scope=$scope phase=${phase.name}" +
                " reason=${reason?.name ?: "NONE"}" +
                " elapsed_ms=${elapsedMillis.coerceIn(-1L,600_000L)}" +
                " count=${count.coerceIn(-1,100_000)}" +
                " slot=${slot.coerceIn(-1,500)}")
        }
    }
}
