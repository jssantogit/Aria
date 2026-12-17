package com.music.aria.download

import java.io.IOException
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * Durable A3 state for explicit user-requested Soulseek acquisitions.
 *
 * Intentionally does NOT contain peer usernames, remote filenames, credentials,
 * search terms, socket IDs, or scratch paths. An AVAILABLE entry records only
 * a verified/published local content URI. A process restart never implies
 * that an in-flight peer connection is still alive.
 *
 * This is a ledger and state contract, not a running background downloader.
 */
internal class A3AcquisitionLedger(private val store:Store) {
    interface Store {
        fun read():String?
        /** Must commit durably before returning true (not SharedPreferences.apply). */
        fun commit(raw:String):Boolean
    }

    @Serializable
    enum class Phase {
        REQUESTED,
        SEARCHING,
        AWAITING_SELECTION,
        SELECTED,
        TRANSFERRING,
        STAGED,
        PUBLISHING,
        AVAILABLE,
        RECONCILE,
        INTERRUPTED,
        FAILED,
        CANCELLED
    }

    @Serializable
    data class Entry(
        val id:String,
        val phase:Phase,
        val contentUri:String?=null,
        val byteCount:Long?=null,
        /** HMAC only, never user recording ID or query metadata in cleartext. */
        val autoRecordingDigest:String?=null,
        val autoReleaseDigest:String?=null,
        /** Opaque root ID joins every slot of one explicit album request. */
        val autoBatchId:String?=null,
        /** Additional HMAC fences for proven former identifiers. Old rows omit this. */
        val autoCompatibilityDigests:List<String> = emptyList(),
        /** Provenance of the requested catalog slot, not authentication of the audio. */
        val canonicalRequestDigest:String?=null,
        /** Quality policy used for this acquisition, keyed and never stored in cleartext. */
        val autoQualityDigest:String?=null,
        /** HMAC of the A2 observed byte digest; only on AVAILABLE. */
        val publishedByteDigest:String?=null,
        /** Exact provider identity durably reserved before A2 makes the destination visible. */
        val pendingContentUri:String?=null,
        /** Other provider identities observed for the same uncertain SAF destination. */
        val destinationUriAliases:List<String> = emptyList(),
        /** Original source copy kept outside the playable catalogue as a recoverable companion. */
        val auxiliaryOnly:Boolean = false,
        val parentJobId:String? = null,
        /** Native source provenance, independently of an optional MB crosswalk. */
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val nativeRequestDigest:String?=null,
    )

    /** Input exists only during explicit admission, never in A3 persistence. */
    data class AutomaticSlot(
        val id:String,
        val recordingId:String,
        val query:String,
        val album:String?,
        val compatibilityRecordingIds:List<String> = emptyList(),
        val canonicalTarget:CanonicalTarget?=null,
        val nativeTarget:NativeTarget?=null,
        /** Canonical serialization of the requested quality profile; only its HMAC is persisted. */
        val qualityProfileKey:String?=null,
    )

    class CanonicalTarget(val recordingMbid:String,val releaseMbid:String,
        val trackMbid:String,val groupMbid:String,val strictExactRelease:Boolean=true) {
        init { require(listOf(recordingMbid,releaseMbid,trackMbid,groupMbid)
            .all { OPAQUE_ID.matches(it.lowercase(Locale.ROOT)) }) }
        val recordingIdentity:String get()="musicbrainz:recording:${recordingMbid.lowercase(Locale.ROOT)}"
        override fun toString()="CanonicalTarget(redacted)"
    }

    /** Exact native catalog identity, not an inferred MBID or audio proof. */
    class NativeTarget(
        val albumKey:String,val slotKey:String,val disc:Int,val track:Int,
    ) {
        init {
            val album=Regex("^apple_music_web:([a-z]{2}):album:([1-9][0-9]{0,11})$")
                .matchEntire(albumKey)
            require(album!=null && Regex("^apple_music_web:"+album.groupValues[1]+
                ":song:[1-9][0-9]{0,11}$").matches(slotKey))
            require(disc in 1..999 && track in 1..9999)
        }
        val recordingIdentity:String get()=slotKey
        override fun toString()="NativeTarget(redacted)"
    }

    /** Safe for UI presentation: never contains the ID, query or peer path. */
    class AutomaticIdentityAlreadyReserved(
        /** Sanitized aggregate for diagnostics; never carries receipt IDs or catalog identities. */
        val conflictingPhases:Map<Phase,Int> = emptyMap(),
    ):
        IllegalStateException("A3 automatic identity previously reserved")

    @Serializable
    private data class Envelope(
        val version:Int,
        val jobs:List<Entry>,
        /** Install-scoped secret committed atomically with the first slot. */
        val autoSalt:String?=null,
    )

    private val lock=Any()
    private val json=Json { ignoreUnknownKeys=false; encodeDefaults=true }
    private var autoSalt:String?=null
    private var items:LinkedHashMap<String,Entry> = load()

    /**
     * Reserve ALL canonical slots before Soulseek discovery or authentication.
     * The same single A3 commit records both fingerprints and their opaque
     * future job IDs. Existing in-flight work remains fenced. Historical
     * receipts are not proof that a playable local asset still exists: the
     * caller's A4/library preflight is the gate for a confirmed local copy.
     * FAILED, INTERRUPTED, RECONCILE and AVAILABLE history therefore cannot
     * by themselves prevent a fresh explicit acquisition.
     */
    fun reserveAutomaticBatch(
        requests:List<AutomaticSlot>,
        /** Serialized by SoulseekActiveSession generation on Android. */
        commitGuard:((()->Unit)->Unit)={ action -> action() },
    ):Unit {
        // Lock order must match A3 AVAILABLE: Soulseek generation -> A3.
        // Never acquire the generation gate while holding the A3 monitor.
        var invoked=false
        commitGuard {
            check(!invoked) { "A3 auto reservation guard invoked twice" }
            invoked=true
            synchronized(lock) {
        require(requests.size in 1..64) { "A3 auto album size invalid" }
        require(requests.map { it.id }.distinct().size==requests.size)
        require(requests.all { slot ->
            validId(slot.id) && slot.recordingId.isNotBlank() &&
                slot.recordingId.length<=180 &&
                !slot.recordingId.any { it.isISOControl() } &&
                (slot.canonicalTarget==null || slot.recordingId==slot.canonicalTarget.recordingIdentity) &&
                (slot.nativeTarget==null || (slot.canonicalTarget==null &&
                    slot.recordingId==slot.nativeTarget.recordingIdentity)) &&
                slot.compatibilityRecordingIds.size<=MAX_COMPATIBILITY_IDS &&
                slot.compatibilityRecordingIds.all { it.isNotBlank() && it.length<=180 &&
                    !it.any(Char::isISOControl) } &&
                slot.query.isNotBlank() && slot.query.length<=120 &&
                !slot.query.any { it.isISOControl() } &&
                (slot.album==null || (slot.album.length<=120 &&
                    !slot.album.any { it.isISOControl() })) &&
                (slot.qualityProfileKey==null || (slot.qualityProfileKey.length in 1..256 &&
                    !slot.qualityProfileKey.any { it.isISOControl() }))
        }) { "A3 auto slot metadata invalid" }
        val salt=autoSalt ?: ByteArray(32).also(SecureRandom()::nextBytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val rows=requests.map { slot ->
            Entry(
                id=slot.id,
                phase=Phase.REQUESTED,
                autoRecordingDigest=fingerprint(salt,"recording",slot.recordingId),
                autoReleaseDigest=fingerprint(
                    salt,"release",slot.query,slot.album.orEmpty()),
                autoBatchId=requests.first().id,
                canonicalRequestDigest=slot.canonicalTarget?.let { canonicalDigest(salt,it) },
                autoQualityDigest=slot.qualityProfileKey?.let {
                    fingerprint(salt,"quality",it)
                },
                nativeRequestDigest=slot.nativeTarget?.let { nativeDigest(salt,it) },
                autoCompatibilityDigests=slot.compatibilityRecordingIds.map {
                    fingerprint(salt,"recording",it)
                }.distinct().filterNot { it==fingerprint(salt,"recording",slot.recordingId) },
            )
        }
        val activeRows=items.values.filter { it.phase in ACTIVE }
        val existingRecordings=activeRows.flatMap(::recordingDigests).toSet()
        val existingReleases=activeRows.mapNotNull { it.autoReleaseDigest }.toSet()
        val requestedRecordings=rows.flatMap(::recordingDigests)
        if(rows.any { it.id in items ||
            recordingDigests(it).any { digest -> digest in existingRecordings } ||
            it.autoReleaseDigest in existingReleases } ||
            requestedRecordings.distinct().size!=requestedRecordings.size ||
            rows.map { it.autoReleaseDigest }.distinct().size!=rows.size) {
            val requestedIdentities=rows.flatMap(::recordingDigests).toSet()
            val requestedReleaseDigests=rows.mapNotNull { it.autoReleaseDigest }.toSet()
            val conflicting=activeRows.filter { existing ->
                existing.id in rows.map { it.id } ||
                    recordingDigests(existing).any { it in requestedIdentities } ||
                    existing.autoReleaseDigest in requestedReleaseDigests
            }.groupingBy { it.phase }.eachCount()
            throw AutomaticIdentityAlreadyReserved(conflicting)
        }
        val retained=LinkedHashMap(items)
        if(retained.size+rows.size>MAX_JOBS) {
            val iterator=retained.entries.iterator()
            while(iterator.hasNext() && retained.size+rows.size>MAX_JOBS) {
                val row=iterator.next().value
                if(row.autoRecordingDigest==null &&
                    row.phase in setOf(Phase.FAILED,Phase.CANCELLED) &&
                    retained.values.none { it.parentJobId==row.id })
                    iterator.remove()
            }
        }
        check(retained.size+rows.size<=MAX_JOBS) {
            "A3 automatic history capacity: requires explicit reconciliation"
        }
        rows.forEach { retained[it.id]=it }
        // Any failed commit leaves both the old in-memory map AND the salt
        // unchanged; never mint a new key over old durable reservations.
        commit(retained,salt)
            }
        }
        // A no-op authorization callback is NOT permission to proceed.
        check(invoked) { "A3 auto reservation was never authorized" }
    }

    /**
     * Only an *entire* automatic release that never left REQUESTED is safe
     * to forget. The P/F worker journals TRANSFERRING synchronously before
     * requesting bytes, so any other phase (including INTERRUPTED after a
     * process crash) prevents release. No URI or published file is touched.
     *
     * With a partial album we keep ALL reservations, even those untouched,
     * until a human explicitly reviews the remaining tracks.
     */
    fun releaseUntransferredAutomaticBatch(jobIds:List<String>):Boolean =
        synchronized(lock) {
            if(jobIds.isEmpty() || jobIds.size>64 ||
                jobIds.distinct().size!=jobIds.size)return@synchronized false
            val rows=jobIds.map { items[it] ?: return@synchronized false }
            val batchId=rows.first().autoBatchId ?: return@synchronized false
            if(rows.any { it.phase!=Phase.REQUESTED ||
                    it.autoRecordingDigest==null ||
                    it.autoReleaseDigest==null ||
                    it.autoBatchId!=batchId } ||
                items.values.count { it.autoBatchId==batchId }!=rows.size)
                return@synchronized false
            val next=LinkedHashMap(items)
            jobIds.forEach { next.remove(it) }
            commit(next)
            true
        }

    /**
     * Finalize only explicitly identified, untouched slots of a completed
     * automatic attempt. Caller must own the original batch and have joined
     * its workers. The complete batch is verified under the ledger lock;
     * REQUESTED is the only phase with proof that no transfer was admitted.
     * No URI, interrupted, failed or published reservation can be released.
     * Return exactly the IDs durably removed, never a speculative UI result.
     */
    fun releaseUntransferredAutomaticSlots(
        batchJobIds:List<String>,eligibleJobIds:Set<String>,
    ):Set<String> = synchronized(lock) {
        if(batchJobIds.size !in 1..64 ||
            batchJobIds.distinct().size!=batchJobIds.size ||
            eligibleJobIds.isEmpty() ||
            !batchJobIds.containsAll(eligibleJobIds))return@synchronized emptySet()
        val rows=batchJobIds.map { items[it] ?: return@synchronized emptySet() }
        val batchId=rows.first().autoBatchId ?: return@synchronized emptySet()
        if(rows.any { it.autoBatchId!=batchId ||
                it.autoRecordingDigest==null || it.autoReleaseDigest==null } ||
            items.values.count { it.autoBatchId==batchId }!=rows.size)
            return@synchronized emptySet()
        val released=rows.filter { it.id in eligibleJobIds &&
            it.phase==Phase.REQUESTED }.map { it.id }.toSet()
        if(released.isEmpty())return@synchronized emptySet()
        val next=LinkedHashMap(items)
        released.forEach { next.remove(it) }
        commit(next)
        released
    }

    /**
     * Release explicitly failed automatic slots only when A3 proves their
     * destination transaction left no public or uncertain URI behind. This
     * keeps a fresh user tap retryable after a terminal pre-publication
     * failure, while AVAILABLE, INTERRUPTED, RECONCILE and PUBLISHING work
     * remain fenced against duplicate transfers.
     */
    fun releaseRetryableFailedAutomaticSlots(
        batchJobIds:List<String>,eligibleJobIds:Set<String>,
    ):Set<String> = synchronized(lock) {
        if(batchJobIds.size !in 1..64 || batchJobIds.distinct().size!=batchJobIds.size ||
            eligibleJobIds.isEmpty() || !batchJobIds.containsAll(eligibleJobIds))
            return@synchronized emptySet()
        val rows=batchJobIds.map { items[it] ?: return@synchronized emptySet() }
        val batchId=rows.first().autoBatchId ?: return@synchronized emptySet()
        if(rows.any { it.autoBatchId!=batchId || it.autoRecordingDigest==null ||
                it.autoReleaseDigest==null } ||
            items.values.count { it.autoBatchId==batchId }!=rows.size)
            return@synchronized emptySet()
        val released=rows.filter { row ->
            row.id in eligibleJobIds && row.phase==Phase.FAILED &&
                row.contentUri==null && row.byteCount==null &&
                row.pendingContentUri==null && row.destinationUriAliases.isEmpty() &&
                row.publishedByteDigest==null && !row.auxiliaryOnly
        }.map { it.id }.toSet()
        if(released.isEmpty())return@synchronized emptySet()
        val next=LinkedHashMap(items)
        released.forEach { next.remove(it) }
        commit(next)
        released
    }

    /**
     * Return an existing auto reservation for a user-approved manual peer,
     * without altering its phase or ever reviving FAILED/AVAILABLE work.
     * A partial recording/release hash match is a canonical conflict and
     * cannot be used to create a second physical audio item.
     */
    fun reservedForExplicitManualReview(
        recordingId:String,query:String,album:String?,
    ):Entry?=synchronized(lock) {
        val salt=autoSalt ?: return@synchronized null
        val recording=fingerprint(salt,"recording",recordingId)
        val release=fingerprint(salt,"release",query,album.orEmpty())
        val matched=items.values.filter {
            recording in recordingDigests(it) ||
                it.autoReleaseDigest==release
        }
        if(matched.isEmpty())return@synchronized null
        if(matched.size!=1 ||
            matched[0].autoRecordingDigest!=recording ||
            matched[0].autoReleaseDigest!=release)
            throw AutomaticIdentityAlreadyReserved()
        matched.single()
    }


    /**
     * Resolve the reservation from the original queue slot. For a canonical
     * entry, trackId is a Track MBID while A3 is keyed by recordingIdentity
     * (the Recording MBID); accepting a raw ID here invites mixing those levels.
     */
    fun reservedForExplicitManualReview(request:SoulseekBatchPlan.Entry):Entry? =
        reservedForExplicitManualReview(
            request.recordingIdentity,request.query,request.album)
    private fun canonicalDigest(salt:String,target:CanonicalTarget):String =
        // Keep the previous exact-edition digest intact. A recording request
        // can never be retrieved as an exact-edition receipt.
        fingerprint(salt,if(target.strictExactRelease) "canonical-request" else "canonical-recording-request",
            target.recordingMbid,target.releaseMbid,
            target.trackMbid,target.groupMbid)

    /** A matching request receipt is provenance ONLY. The caller must not
     * create a provider identity edge or mark an exact edition playable from it. */
    fun publishedCanonicalRequest(target:CanonicalTarget):Entry?=synchronized(lock) {
        val salt=autoSalt ?:return@synchronized null
        val digest=canonicalDigest(salt,target)
        items.values.singleOrNull { it.phase==Phase.AVAILABLE &&
            it.canonicalRequestDigest==digest &&
            it.autoRecordingDigest==fingerprint(salt,"recording",target.recordingIdentity) &&
            it.publishedByteDigest!=null }
    }

    private fun nativeDigest(salt:String,target:NativeTarget):String =
        fingerprint(salt,"native-catalog-request-v1",target.albumKey,target.slotKey,
            target.disc.toString(),target.track.toString())

    /** Retrieve exact native request provenance only after durable publication. */
    fun publishedNativeRequest(target:NativeTarget):Entry?=synchronized(lock) {
        val salt=autoSalt ?:return@synchronized null
        val digest=nativeDigest(salt,target)
        items.values.singleOrNull { it.phase==Phase.AVAILABLE &&
            it.nativeRequestDigest==digest &&
            it.autoRecordingDigest==fingerprint(salt,"recording",target.recordingIdentity) &&
            it.publishedByteDigest!=null }
    }

    /** Compare a newly observed local byte digest, never a catalog ID or tag.
     * No I/O or implicit authorization; old receipts without a digest are unknown. */
    fun matchesPublishedBytes(id:String,uri:String,byteCount:Long,sha256Hex:String):Boolean =
        synchronized(lock) {
            val salt=autoSalt ?:return@synchronized false
            val entry=items[id] ?:return@synchronized false
            entry.phase==Phase.AVAILABLE && entry.contentUri==uri && entry.byteCount==byteCount &&
                DIGEST.matches(sha256Hex.lowercase(Locale.ROOT)) &&
                entry.publishedByteDigest==fingerprint(salt,"published-bytes",sha256Hex)
        }

    /** Match only the original request's Recording HMAC; never musical proof. */
    fun matchesPublishedRecording(id:String,recordingMbid:String):Boolean=synchronized(lock) {
        val salt=autoSalt ?:return@synchronized false
        val entry=items[id] ?:return@synchronized false
        entry.phase==Phase.AVAILABLE && entry.canonicalRequestDigest!=null &&
            OPAQUE_ID.matches(recordingMbid) && entry.autoRecordingDigest==
            fingerprint(salt,"recording","musicbrainz:recording:$recordingMbid")
    }

    /** Local candidate receipts for an identity; bytes still require A4 verification. */
    fun availableAutomaticEntries(
        recordingId:String,
        target:AutomaticSlot,
    ):List<Entry> = synchronized(lock) {
        val salt=autoSalt ?:return@synchronized emptyList()
        if(recordingId.isBlank() || recordingId.length>180 || recordingId.any(Char::isISOControl))
            return@synchronized emptyList()
        val qualityProfileKey=target.qualityProfileKey ?: return@synchronized emptyList()
        if(qualityProfileKey.isBlank() || qualityProfileKey.length>256 ||
            qualityProfileKey.any(Char::isISOControl))return@synchronized emptyList()
        val targetDigest=when {
            target.canonicalTarget!=null && target.nativeTarget==null ->
                canonicalDigest(salt,target.canonicalTarget)
            target.nativeTarget!=null && target.canonicalTarget==null ->
                nativeDigest(salt,target.nativeTarget)
            else -> return@synchronized emptyList()
        }
        val digest=fingerprint(salt,"recording",recordingId)
        val qualityDigest=fingerprint(salt,"quality",qualityProfileKey)
        items.values.filter { it.phase==Phase.AVAILABLE && digest in recordingDigests(it) &&
            it.autoQualityDigest==qualityDigest &&
            (it.canonicalRequestDigest==targetDigest || it.nativeRequestDigest==targetDigest) }
    }

    private fun recordingDigests(entry:Entry):List<String> =
        listOfNotNull(entry.autoRecordingDigest)+entry.autoCompatibilityDigests

    private fun fingerprint(salt:String,kind:String,vararg values:String):String {
        val mac=Mac.getInstance("HmacSHA256")
        val key=ByteArray(32) { i ->
            salt.substring(i*2,i*2+2).toInt(16).toByte()
        }
        mac.init(SecretKeySpec(key,"HmacSHA256"))
        val input=buildString {
            append(kind)
            for(value in values) {
                val normalized=value.trim().lowercase(Locale.ROOT)
                    .replace(Regex("\\s+")," ")
                append(0.toChar())
                append(normalized.length)
                append(':')
                append(normalized)
            }
        }
        return mac.doFinal(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun all():List<Entry> = synchronized(lock) { items.values.toList() }
    fun get(id:String):Entry?=synchronized(lock){items[id]}

    fun create(id:String):Entry = synchronized(lock) {
        require(validId(id)) { "A3 acquisition ID must be opaque UUID" }
        check(id !in items) { "A3 acquisition ID already exists" }
        // Reclaim ONLY terminal failed/cancelled jobs. Never drop AVAILABLE
        // content-URI ownership or INTERRUPTED/PUBLISHING reconciliation.
        val retained=LinkedHashMap(items)
        if(retained.size>=MAX_JOBS) {
            val iterator=retained.entries.iterator()
            while(iterator.hasNext() && retained.size>=MAX_JOBS) {
                val row=iterator.next().value
                if(row.autoRecordingDigest==null &&
                    row.phase in setOf(Phase.FAILED,Phase.CANCELLED) &&
                    retained.values.none { it.parentJobId==row.id })
                    iterator.remove()
            }
        }
        check(retained.size<MAX_JOBS) { "A3 journal capacity exhausted" }
        val record=Entry(id,Phase.REQUESTED)
        commit(retained + (id to record))
        record
    }

    /** Reserve a separately verified original-file receipt without a catalog identity claim. */
    fun createAuxiliaryStaged(id:String,parentJobId:String):Entry=synchronized(lock) {
        require(validId(id) && validId(parentJobId) && id!=parentJobId)
        check(items[parentJobId]?.phase==Phase.STAGED) {
            "A3 original companion requires a staged parent acquisition"
        }
        check(id !in items)
        check(items.size<MAX_JOBS) { "A3 journal capacity exhausted" }
        val entry=Entry(id=id,phase=Phase.STAGED,auxiliaryOnly=true,parentJobId=parentJobId)
        commit(items + (id to entry))
        entry
    }

    fun advance(id:String,target:Phase):Entry = synchronized(lock) {
        check(target !in setOf(Phase.AVAILABLE,Phase.RECONCILE,
            Phase.REQUESTED,Phase.INTERRUPTED)) {
            "A3 destination requires explicit transition method"
        }
        val old=items[id] ?: error("A3 unknown acquisition ID")
        check(target in allowed.getValue(old.phase)) {
            "A3 illegal state transition"
        }
        check(old.pendingContentUri==null) {
            "A3 cannot discard a reserved destination without confirmed provider rollback"
        }
        val record=old.copy(phase=target,contentUri=null,byteCount=null,pendingContentUri=null)
        commit(items + (id to record))
        record
    }

    /**
     * Persist the provider's exact pending destination identity BEFORE copying
     * bytes or making it visible. If the process dies after provider publish,
     * cold-start recovery can still inspect this exact URI and must not retry.
     */
    fun reserveDestination(id:String,contentUri:String):Entry=synchronized(lock) {
        require(validUri(contentUri)) { "A3 expected pending local content URI" }
        val old=items[id] ?: error("A3 unknown acquisition ID")
        check(old.phase==Phase.PUBLISHING) { "A3 destination reservation requires PUBLISHING" }
        check(old.pendingContentUri==null || old.pendingContentUri==contentUri) {
            "A3 destination identity cannot change during publication"
        }
        check(items.values.none { it.id!=id &&
            (it.contentUri==contentUri || it.pendingContentUri==contentUri ||
                contentUri in it.destinationUriAliases)
        }) { "A3 destination URI already reserved or owned" }
        if(old.pendingContentUri==contentUri)return@synchronized old
        val next=old.copy(pendingContentUri=contentUri)
        commit(items + (id to next))
        next
    }

    /** Persist a provider-returned URI when SAF rename changes document identity. */
    fun recordDestinationUriAlias(id:String,reservedUri:String,observedUri:String):Entry =
        synchronized(lock) {
            require(validUri(reservedUri) && validUri(observedUri)) {
                "A3 destination alias requires content URIs"
            }
            val old=items[id] ?: error("A3 unknown acquisition ID")
            check(old.phase==Phase.PUBLISHING && old.pendingContentUri==reservedUri) {
                "A3 destination alias requires its original PUBLISHING reservation"
            }
            if(observedUri==reservedUri || observedUri in old.destinationUriAliases)
                return@synchronized old
            check(items.values.none { row -> row.id!=id &&
                (row.contentUri==observedUri || row.pendingContentUri==observedUri ||
                    observedUri in row.destinationUriAliases)
            }) { "A3 observed destination URI already reserved or owned" }
            check(old.destinationUriAliases.size<4) { "A3 destination alias limit exceeded" }
            val next=old.copy(destinationUriAliases=old.destinationUriAliases+observedUri)
            commit(items + (id to next))
            next
        }

    /** Clear every identity only after A2 positively confirms exact-item deletion. */
    fun clearDestinationReservation(id:String,contentUri:String):Boolean=synchronized(lock) {
        val old=items[id] ?: return@synchronized false
        if(old.phase!=Phase.PUBLISHING || old.pendingContentUri!=contentUri)
            return@synchronized false
        commit(items + (id to old.copy(pendingContentUri=null,destinationUriAliases=emptyList())))
        true
    }

    /**
     * Must be called only after A2 finished publishing and returned an actual
     * local content URI. The Android publication coordinator reopens the destination URI and verifies byte count plus SHA-256 before this transition; callers outside that path must provide equivalent verification. The future playback layer must still verify it can open
     * the published file before exposing it as playable.
     */
    fun available(id:String,contentUri:String,byteCount:Long,observedSha256Hex:String?=null):Entry =
        synchronized(lock) {
            require(validUri(contentUri)) { "A3 expected local content URI" }
            require(byteCount in 1..MAX_BYTES){"A3 invalid published byte count"}
            val old=items[id] ?: error("A3 unknown acquisition ID")
            check(old.phase==Phase.PUBLISHING){"A3 cannot claim uncompleted transfer"}
            check(old.pendingContentUri==null || old.pendingContentUri==contentUri) {
                "A3 published URI differs from its reserved destination"
            }
            check(old.destinationUriAliases.isEmpty()) {
                "A3 cannot commit AVAILABLE while provider destination identity is ambiguous"
            }
            check(items.values.none { it.id!=id &&
                (it.contentUri==contentUri || it.pendingContentUri==contentUri ||
                    contentUri in it.destinationUriAliases)
            }){"A3 published URI already reserved or owned by another acquisition"}
            require(observedSha256Hex==null || DIGEST.matches(observedSha256Hex.lowercase(Locale.ROOT))) {
                "A3 invalid publication digest"
            }
            val salt=autoSalt ?: if(observedSha256Hex!=null) ByteArray(32)
                .also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
                else null
            val record=old.copy(phase=Phase.AVAILABLE,
                contentUri=contentUri,byteCount=byteCount,pendingContentUri=null,
                publishedByteDigest=observedSha256Hex?.let { fingerprint(checkNotNull(salt),"published-bytes",it) })
            commit(items + (id to record),salt)
            record
        }

    /**
     * The provider made an audio URI visible, but the AVAILABLE commit and
     * compensating deletion both failed. Preserve URI across process death
     * so a later explicit reconciliation can inspect/delete this exact item.
     * NEVER automatically resume or retry a RECONCILE job.
     */
    fun reconcile(id:String,contentUri:String,byteCount:Long):Entry =
        synchronized(lock) {
            require(validUri(contentUri)){"A3 reconcile requires a content URI"}
            require(byteCount in 1..MAX_BYTES){"A3 reconcile byte count invalid"}
            val old=items[id] ?: error("A3 unknown acquisition ID")
            check(old.phase==Phase.PUBLISHING) {
                "A3 may only reconcile a previously publishing artifact"
            }
            val reservedCandidates=(listOfNotNull(old.pendingContentUri)+old.destinationUriAliases)
            if(reservedCandidates.isNotEmpty())check(contentUri in reservedCandidates) {
                "A3 reconciliation URI was not observed for this destination"
            }
            check(items.values.none { it.id!=id &&
                (it.contentUri==contentUri || it.pendingContentUri==contentUri ||
                    contentUri in it.destinationUriAliases)
            }){"A3 reconciliation URI already reserved or owned"}
            val candidates=(listOfNotNull(old.pendingContentUri)+old.destinationUriAliases).distinct()
            val next=old.copy(phase=Phase.RECONCILE,
                contentUri=contentUri,byteCount=byteCount,pendingContentUri=null,
                destinationUriAliases=candidates.filterNot { it==contentUri })
            commit(items + (id to next))
            next
        }

    /** Cold-start reconciliation is fail-closed: do NOT revive stale sockets.
     * A PUBLISHING row with a precommitted destination becomes RECONCILE, not
     * INTERRUPTED: provider visibility may have happened immediately before death. */
    fun interruptActiveOnColdStart():Int=synchronized(lock) {
        var releasedUnstarted=0
        val changed=LinkedHashMap<String,Entry>()
        items.forEach { (id,row) ->
            when {
                // Automatic REQUESTED rows are committed before any search,
                // login, or peer work starts. After process death there is no
                // worker that can still use this reservation, and this phase
                // cannot have published bytes. Drop only this proven-safe
                // pre-transfer state so a fresh user action can retry it.
                row.phase==Phase.REQUESTED && row.autoRecordingDigest!=null &&
                    row.autoReleaseDigest!=null && row.pendingContentUri==null &&
                    row.destinationUriAliases.isEmpty() && row.contentUri==null &&
                    row.byteCount==null && row.publishedByteDigest==null &&
                    !row.auxiliaryOnly -> releasedUnstarted++
                row.phase==Phase.PUBLISHING && row.pendingContentUri!=null ->
                    changed[id]=row.copy(phase=Phase.RECONCILE,contentUri=row.pendingContentUri,
                        byteCount=null,pendingContentUri=null)
                row.phase in ACTIVE -> row.copy(phase=Phase.INTERRUPTED,
                    contentUri=null,byteCount=null,pendingContentUri=null).also { changed[id]=it }
                else -> changed[id]=row
            }
        }
        val count=items.values.count { it.phase in ACTIVE }
        if(count>0 || releasedUnstarted>0)commit(changed)
        count
    }

    /** Requires a fresh explicit user action; no silent requery/re-download. */
    fun retry(id:String):Entry=synchronized(lock) {
        val old=items[id] ?: error("A3 unknown acquisition ID")
        // Auto jobs use a separately persisted identity fence. A FAILED or
        // INTERRUPTED auto slot may have started P/F or published an artifact
        // that could not be committed. The legacy retry API has no proof of
        // rollback and must not reanimate the original UUID.
        check(old.autoRecordingDigest==null && old.autoReleaseDigest==null) {
            "A3 automatic work requires explicit physical reconciliation"
        }
        check(old.phase in setOf(Phase.INTERRUPTED,Phase.FAILED)) {
            "A3 only interrupted or failed work may retry"
        }
        val record=old.copy(phase=Phase.SEARCHING,contentUri=null,byteCount=null)
        commit(items + (id to record))
        record
    }

    private fun commit(updated:Map<String,Entry>,salt:String?=autoSalt) {
        val next=LinkedHashMap(updated)
        val raw=json.encodeToString(Envelope(VERSION,next.values.toList(),salt))
        if(!store.commit(raw))throw IOException("A3 journal commit failed")
        items=next
        autoSalt=salt
    }

    private fun load():LinkedHashMap<String,Entry> {
        val raw=store.read() ?: return linkedMapOf()
        val decoded=try{
            json.decodeFromString<Envelope>(raw)
        }catch(e:Exception){
            throw IOException("A3 acquisition journal format invalid",e)
        }
        if(decoded.version!=VERSION || decoded.jobs.size>MAX_JOBS ||
            (decoded.autoSalt!=null && !DIGEST.matches(decoded.autoSalt)) ||
            (decoded.autoSalt==null && decoded.jobs.any {
                it.autoRecordingDigest!=null || it.autoReleaseDigest!=null ||
                    it.autoCompatibilityDigests.isNotEmpty() || it.canonicalRequestDigest!=null ||
                    it.nativeRequestDigest!=null || it.autoQualityDigest!=null ||
                    it.publishedByteDigest!=null
            }) ||
            decoded.jobs.any { !validId(it.id) ||
                ((it.autoRecordingDigest==null)!=(it.autoReleaseDigest==null)) ||
                (it.autoBatchId!=null && (!validId(it.autoBatchId) ||
                    it.autoRecordingDigest==null)) ||
                (it.autoRecordingDigest!=null &&
                    !DIGEST.matches(it.autoRecordingDigest)) ||
                (it.autoReleaseDigest!=null &&
                    !DIGEST.matches(it.autoReleaseDigest)) ||
                (it.canonicalRequestDigest!=null && (it.autoRecordingDigest==null ||
                    !DIGEST.matches(it.canonicalRequestDigest))) ||
                (it.nativeRequestDigest!=null && (it.autoRecordingDigest==null ||
                    it.canonicalRequestDigest!=null || !DIGEST.matches(it.nativeRequestDigest))) ||
                (it.autoQualityDigest!=null && (it.autoRecordingDigest==null ||
                    !DIGEST.matches(it.autoQualityDigest))) ||
                (it.publishedByteDigest!=null && (it.phase!=Phase.AVAILABLE ||
                    !DIGEST.matches(it.publishedByteDigest))) ||
                (it.autoCompatibilityDigests.isNotEmpty() && it.autoRecordingDigest==null) ||
                it.autoCompatibilityDigests.size>MAX_COMPATIBILITY_IDS ||
                it.autoCompatibilityDigests.any { digest -> !DIGEST.matches(digest) } ||
                (it.phase==Phase.AVAILABLE &&
                    (!validUri(it.contentUri.orEmpty()) ||
                    it.byteCount==null || it.byteCount !in 1L..MAX_BYTES ||
                    it.pendingContentUri!=null)) ||
                (it.phase==Phase.RECONCILE &&
                    (!validUri(it.contentUri.orEmpty()) ||
                    (it.byteCount!=null && it.byteCount !in 1L..MAX_BYTES) ||
                    it.pendingContentUri!=null)) ||
                (it.phase !in setOf(Phase.AVAILABLE,Phase.RECONCILE) &&
                    (it.contentUri!=null || it.byteCount!=null)) ||
                (it.pendingContentUri!=null &&
                    (it.phase!=Phase.PUBLISHING || !validUri(it.pendingContentUri))) ||
                it.destinationUriAliases.size>4 ||
                it.destinationUriAliases.distinct().size!=it.destinationUriAliases.size ||
                it.destinationUriAliases.any { uri -> !validUri(uri) ||
                    uri==it.contentUri || uri==it.pendingContentUri } ||
                (it.destinationUriAliases.isNotEmpty() &&
                    it.phase !in setOf(Phase.PUBLISHING,Phase.RECONCILE)) ||
                (it.auxiliaryOnly != (it.parentJobId!=null)) ||
                (it.parentJobId!=null && (!validId(it.parentJobId) ||
                    it.autoRecordingDigest!=null || it.canonicalRequestDigest!=null ||
                    it.nativeRequestDigest!=null || it.autoQualityDigest!=null))
            } || decoded.jobs.map{it.id}.toSet().size!=decoded.jobs.size ||
            decoded.jobs.any { row -> row.parentJobId?.let { parent ->
                decoded.jobs.none { it.id==parent && !it.auxiliaryOnly }
            }==true } ||
            decoded.jobs.flatMap(::recordingDigests).let { it.distinct().size!=it.size } ||
            decoded.jobs.mapNotNull{it.autoReleaseDigest}.distinct().size !=
                decoded.jobs.count { it.autoReleaseDigest!=null } ||
            (decoded.jobs.flatMap { row ->
                listOfNotNull(row.contentUri,row.pendingContentUri)+row.destinationUriAliases
            }).let { it.distinct().size!=it.size }) {
            throw IOException("A3 acquisition journal consistency violation")
        }
        autoSalt=decoded.autoSalt
        return LinkedHashMap<String,Entry>().apply {
            decoded.jobs.forEach { put(it.id,it) }
        }
    }

    private fun validId(id:String):Boolean=OPAQUE_ID.matches(id)
    private fun validUri(uri:String):Boolean {
        if(uri.length !in 18..2048 || uri.any { it.isWhitespace() || it.code<0x20 })
            return false
        return runCatching {
            val p=URI(uri)
            p.scheme.equals("content",ignoreCase=true) &&
                !p.rawAuthority.isNullOrBlank() && (p.rawPath?.length ?: 0) > 1 &&
                p.rawFragment==null && p.rawUserInfo==null
        }.getOrDefault(false)
    }

    private companion object {
        const val VERSION=1
        val DIGEST=Regex("[0-9a-f]{64}")
        const val MAX_JOBS=2048
        const val MAX_COMPATIBILITY_IDS=8
        val MAX_BYTES=com.music.aria.acquisition.a0.A0ObservedTransferLimits.MAX_AUDIO_BYTES
        val OPAQUE_ID=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val ACTIVE=setOf(Phase.REQUESTED,Phase.SEARCHING,Phase.AWAITING_SELECTION,
            Phase.SELECTED,Phase.TRANSFERRING,Phase.STAGED,Phase.PUBLISHING)
        val allowed=mapOf(
            Phase.REQUESTED to setOf(Phase.SEARCHING,Phase.CANCELLED,Phase.FAILED),
            Phase.SEARCHING to setOf(Phase.AWAITING_SELECTION,Phase.CANCELLED,Phase.FAILED),
            Phase.AWAITING_SELECTION to setOf(Phase.SELECTED,Phase.CANCELLED,Phase.FAILED),
            Phase.SELECTED to setOf(Phase.TRANSFERRING,Phase.CANCELLED,Phase.FAILED),
            Phase.TRANSFERRING to setOf(Phase.STAGED,Phase.CANCELLED,Phase.FAILED),
            Phase.STAGED to setOf(Phase.PUBLISHING,Phase.CANCELLED,Phase.FAILED),
            Phase.PUBLISHING to setOf(Phase.CANCELLED,Phase.FAILED),
            Phase.AVAILABLE to emptySet(),
            Phase.RECONCILE to emptySet(),
            Phase.INTERRUPTED to setOf(Phase.CANCELLED),
            Phase.FAILED to setOf(Phase.CANCELLED),
            Phase.CANCELLED to emptySet()
        )
    }
}
