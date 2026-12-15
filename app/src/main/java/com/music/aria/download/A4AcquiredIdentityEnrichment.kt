package com.music.aria.download

import android.content.Context
import com.music.aria.acquisition.a0.A0AcquisitionDiagnostics
import android.net.Uri
import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.MediaAssetEntity
import com.music.aria.data.catalog.RecordingEntity
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.settings.AppSettings
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.ui.screens.CatalogLibraryLocalIdentityRepository
import com.music.aria.ui.screens.CatalogLibraryTrackReference
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** No automatic network discovery for an ordinary pre-existing library row. */
internal object A4AcquiredIdentityEnrichment {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var active:Job?=null
    private val passMutex=Mutex()
    private const val MAX_RECEIPTS_PER_PASS=64
    private const val PROVIDER_TIMEOUT=45_000L
    private val providers=listOf("musicbrainz","apple_music_web","itunes")

    @Synchronized
    fun schedule(context:Context,db:CanonicalCatalogDatabase) {
        val app=context.applicationContext
        if(active?.isActive==true)return
        active=scope.launch {
            try {
                if(A3AndroidAcquisitionLedger.get(app).all().any {
                    it.phase==A3AcquisitionLedger.Phase.AVAILABLE && it.publishedByteDigest!=null
                })runCatching { A4AcquiredEnrichmentWorker.ensureScheduled(app) }
                runPass(app,db)
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(_:Exception) {
                trace("pass_failed")
            }
        }
    }

    private data class Snapshot(
        val asset:MediaAssetEntity,
        val recording:RecordingEntity,
        val fingerprint:String,
        val embeddedMbid:String?,
        val isrc:String?,
        val album:String?,
        val completed:Set<String>,
    )

    private suspend fun snapshot(db:CanonicalCatalogDatabase,uri:String,hasCatalog:Boolean=false):Snapshot?=
        db.withTransaction {
            val dao=db.catalogDao()
            val asset=dao.mediaAsset(CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER,uri)
                ?:return@withTransaction null
            if(asset.uri!=uri)return@withTransaction null
            val tags=dao.mediaAssetTagsById(asset.id) ?:return@withTransaction null
            val fp=tags.localSourceFingerprint?.takeIf { it.isNotBlank() } ?:return@withTransaction null
            if(tags.localParsedFingerprint!=fp)return@withTransaction null
            val recording=dao.recordingById(asset.recordingId) ?:return@withTransaction null
            val observations=dao.localRecordingIdentityEvidenceForAsset(asset.id)
            val mbids=observations.filter { it.kind=="musicbrainz-recording" }
                .map { it.externalId }.distinct()
            val rawCodes=observations.filter { it.kind=="isrc" }.map { it.externalId }.distinct()
            val codes=IsrcNormalizer.normalizeDistinct(rawCodes)
            if(mbids.size>1 || codes.size>1 || rawCodes.size!=codes.size ||
                (!hasCatalog && mbids.isEmpty() && codes.isEmpty()))return@withTransaction null
            val albums=dao.catalogReleaseTracksForRecording(recording.id).mapNotNull { track ->
                val sources=dao.catalogReleaseTrackSources(track.releaseId,recording.id)
                if(sources.none { it.provider=="local-tags" })null
                else dao.releaseById(track.releaseId)?.title?.takeIf(String::isNotBlank)
            }.distinct()
            val repo=CatalogLibraryLocalIdentityRepository(db)
            val done=providers.filter { provider ->
                val keys=observations.filter { it.kind=="acquired-verified-provider:$provider" }
                    .map { it.externalId }.distinct()
                keys.isNotEmpty() && keys.all {
                    repo.trustedRecordingId(CatalogLibraryTrackReference(provider,it))==recording.id
                }
            }.toSet()
            Snapshot(asset,recording,fp,mbids.singleOrNull(),codes.singleOrNull(),
                albums.singleOrNull(),done)
        }

    /**
     * Only exact provider URIs or an Android MediaStore mapping are eligible.
     * A same-name/size file, a guessed path or an unrelated duplicate cannot
     * substitute for the receipt. The bytes are checked independently later.
     */
    private fun equivalentUris(context:Context,raw:String):Set<String> =
        A4AcquiredAssetUris.equivalent(context,raw)

    private fun lease(provider:String,exactAms:Boolean=false):ProviderReadLease? {
        val gate=ProviderRuntime.gateOrNull()
        val mb=ProviderCapability.IDENTITY to BuiltInProviderKeys.MUSICBRAINZ
        val required=when(provider) {
            "musicbrainz" -> listOf(mb)
            "apple_music_web" -> listOf(mb,ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.APPLE_MUSIC_WEB) +
                (if(exactAms) listOf(
                    ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
                    ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ)
                else emptyList())
            "itunes" -> listOf(mb,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.MUSICBRAINZ,
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.ITUNES)
            else -> return null
        }
        return ProviderReadLease.acquire(gate,required)
    }

    internal suspend fun runPass(context:Context,db:CanonicalCatalogDatabase) =
        passMutex.withLock { process(context,db) }

    private suspend fun process(context:Context,db:CanonicalCatalogDatabase) {
        val ledger=A3AndroidAcquisitionLedger.get(context)
        A4AcquiredRequestHints.prune(context,ledger)
        A4AcquiredNativeRequestHints.prune(context,ledger)
        val prefs=context.getSharedPreferences("aria_acquired_identity_retry_v1",Context.MODE_PRIVATE)
        val adapters=A4AcquiredProviderIdentity()
        val repository=CatalogLibraryLocalIdentityRepository(db)
        // Match the established editorial catalog default when locale is absent.
        val market=Locale.getDefault().country.lowercase(Locale.ROOT)
            .takeIf { Regex("^[a-z]{2}$").matches(it) } ?: "br"
        var attempted=0
        var linked=0
        var visited=0
        val coverage=A4AcquiredCoverageWindow(providers)
        var unresolvedReceipts=0
        var unavailableReceipts=0
        val deadline=android.os.SystemClock.elapsedRealtime()+7*60_000L
        // Rotate the bounded work window across process restarts. Otherwise
        // permanently unavailable early rows can starve later downloads.
        val entries=ledger.all().filter {
            it.phase==A3AcquisitionLedger.Phase.AVAILABLE && it.publishedByteDigest!=null
        }.sortedBy { it.id }
        val cursor=prefs.getString("cursor",null)
        val start=cursor?.let { key -> entries.indexOfFirst { it.id>key }.takeIf { it>=0 } } ?:0
        val ordered=entries.drop(start)+entries.take(start)
        for(entry in ordered) {
            currentCoroutineContext().ensureActive()
            if(visited>=MAX_RECEIPTS_PER_PASS || android.os.SystemClock.elapsedRealtime()>=deadline)break
            visited++
            prefs.edit().putString("cursor",entry.id).apply()
            val uri=entry.contentUri ?:continue
            val request=A4AcquiredRequestHints.read(context,ledger,entry)
            val native=A4AcquiredNativeRequestHints.read(context,ledger,entry)
            fun receiptStep(reason:A0AcquisitionDiagnostics.AdmissionReason) {
                A0AcquisitionDiagnostics.receipt(0,entry.id,A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,reason)
            }
            if(entry.nativeRequestDigest!=null && native==null) {
                receiptStep(A0AcquisitionDiagnostics.AdmissionReason.INDEX_HINT_UNAVAILABLE)
                unresolvedReceipts++;continue
            }
            val catalog=request?.catalog
            val hasCatalog=catalog!=null || native!=null
            val candidates=equivalentUris(context,uri).mapNotNull { snapshot(db,it,hasCatalog) }
                .distinctBy { it.asset.id }
            val candidate=candidates.singleOrNull()
            if(candidate==null) {
                receiptStep(A0AcquisitionDiagnostics.AdmissionReason.INDEX_SNAPSHOT_UNAVAILABLE)
                unresolvedReceipts++;continue
            }
            var local:Snapshot=candidate
            coverage.indexed(local.asset.id)
            // Even a fully enriched row needs current receipt integrity before
            // it contributes to measured provider coverage. A stale Room
            // snapshot alone cannot count a deleted or externally edited file.
            val initialToken=verifyLocal(context,ledger,entry,local)
            if(initialToken==null || (hasCatalog && initialToken.assetFingerprint!=local.fingerprint)) {
                unavailableReceipts++
                receiptStep(A0AcquisitionDiagnostics.AdmissionReason.INDEX_RECEIPT_REJECTED)
                coverage.invalidate(local.asset.id)
                continue
            }
            receiptStep(A0AcquisitionDiagnostics.AdmissionReason.INDEX_RECEIPT_VERIFIED)
            if(native!=null) {
                // Inherit the actual source slot first, without contacting or
                // requiring any enrichment provider. Do not route native
                // receipts through a mandatory MB anchor.
                val inherited=attempt {
                    repository.persistNativeAcquiredAlias(ledger,initialToken,
                        local.asset.id,local.recording,native)
                }==true
                receiptStep(if(inherited) A0AcquisitionDiagnostics.AdmissionReason.NATIVE_ALIAS_SAVED
                    else A0AcquisitionDiagnostics.AdmissionReason.NATIVE_ALIAS_REJECTED)
                if(inherited) {
                    linked++
                    coverage.verified(local.asset.id,local.completed+setOf("apple_music_web"))
                } else coverage.invalidate(local.asset.id)
                // Optional cross-provider discovery for native-origin
                // receipts needs its own explicit corroboration contract.
                continue
            }
            if(hasCatalog && request!=null && catalog!=null) {
                if(local.embeddedMbid?.let { it!=request.recordingMbid }==true) {
                    coverage.invalidate(local.asset.id)
                    trace("requested_recording_conflict");continue
                }
                coverage.verified(local.asset.id,local.completed)
                val origin=buildList {
                    add(CatalogLibraryTrackReference("musicbrainz",request.recordingMbid,
                        catalog.title,catalog.artist,catalog.durationMs))
                    val source=when(request.sourceProvider) {
                        "APPLE_MUSIC" -> "apple_music_web"
                        "ITUNES" -> "itunes"
                        else -> null
                    }
                    if(source!=null && request.nativeTrackId(checkNotNull(request.sourceProvider))!=null)
                        request.sourceSlotKey?.let {
                            add(CatalogLibraryTrackReference(source,it,catalog.title,catalog.artist,catalog.durationMs))
                        }
                }.filter { it.providerKey !in local.completed }
                if(origin.isNotEmpty()) {
                    // Inheritance needs no network or current provider lease.
                    // The actual receipt and immutable admitted source slot
                    // remain the authority, even when the source is disabled.
                    attempted++
                    val token=initialToken
                    val inheritedSnapshot=local
                    for(reference in origin) {
                        currentCoroutineContext().ensureActive()
                        val saved=attempt {
                            repository.persistAcquiredAlias(ledger,token,inheritedSnapshot.asset.id,inheritedSnapshot.fingerprint,
                                inheritedSnapshot.recording,request.recordingMbid,reference,requestHint=request) { true }
                        }==true
                        receiptStep(if(saved) A0AcquisitionDiagnostics.AdmissionReason.CATALOG_ALIAS_SAVED
                            else A0AcquisitionDiagnostics.AdmissionReason.CATALOG_ALIAS_REJECTED)
                        if(saved) {
                            linked++
                            coverage.linked(local.asset.id,reference.providerKey)
                        } else if(reference.providerKey=="musicbrainz")break
                    }
                    val refreshed=snapshot(db,inheritedSnapshot.asset.uri,true)
                    if(refreshed==null || refreshed.asset.id!=inheritedSnapshot.asset.id) {
                        coverage.invalidate(inheritedSnapshot.asset.id)
                        unresolvedReceipts++
                        continue
                    }
                    local=refreshed
                    if(local.fingerprint!=initialToken.assetFingerprint) {
                        coverage.invalidate(local.asset.id)
                        continue
                    }
                    coverage.verified(local.asset.id,local.completed)
                }
            } else coverage.verified(local.asset.id,local.completed)
            if(!AppSettings.downloadsAllowedNow)continue
            val missing=providers.filter { it !in local.completed }
            if(missing.isEmpty())continue
            fun key(provider:String)="${entry.id}:$provider"
            fun retry(provider:String)=A4IdentityRetry.decode(prefs.getString(key(provider),null),local.fingerprint)
            fun due(provider:String)=retry(provider).isDue(System.currentTimeMillis())
            fun failed(provider:String) {
                val next=retry(provider).afterFailure(System.currentTimeMillis())
                prefs.edit().putString(key(provider),next.encode()).commit()
            }
            fun succeeded(provider:String) { prefs.edit().remove(key(provider)).commit() }

            val eligible=missing.filter { due(it) && lease(it)!=null }
            if(eligible.isEmpty() || ("musicbrainz" !in local.completed && "musicbrainz" !in eligible))continue
            val mbLease=lease("musicbrainz") ?:continue
            fun current(readLease:ProviderReadLease):Boolean =
                AppSettings.downloadsAllowedNow &&
                    readLease.isCurrentFor(ProviderRuntime.gateOrNull()) &&
                    mbLease.isCurrentFor(ProviderRuntime.gateOrNull())
            if(!current(mbLease))continue
            attempted++
            val anchor=attempt {
                if(request?.catalog!=null)adapters.catalogMusicBrainz(request,local.recording,local.isrc)
                else adapters.musicBrainz(local.recording,local.embeddedMbid,local.isrc,local.album)
            }
            if(anchor==null || !current(mbLease)) {
                if(current(mbLease))eligible.forEach(::failed)
                continue
            }
            // A native catalog request must not be enriched as another
            // Recording if the independently read tags contradict the request.
            if(entry.canonicalRequestDigest!=null &&
                !ledger.matchesPublishedRecording(entry.id,anchor.musicBrainzId)) {
                coverage.invalidate(local.asset.id)
                trace("requested_recording_conflict")
                eligible.forEach(::failed)
                continue
            }

            val hint=request?.takeIf { it.recordingMbid==anchor.musicBrainzId }
            val discoveryAnchor=anchor.copy(releaseCandidates=(listOfNotNull(hint?.releaseMbid)+
                anchor.releaseCandidates).distinct().take(4))
            val observed=mutableListOf<Pair<ProviderReadLease,A4ProviderIdentityObservation>>()
            if("musicbrainz" in eligible) observed.add(mbLease to A4ProviderIdentityObservation(anchor.reference()))
            for(provider in eligible.filter { it!="musicbrainz" }) {
                val exactAms=provider=="apple_music_web" && discoveryAnchor.releaseCandidates.isNotEmpty()
                val exactLease=if(exactAms)lease(provider,true) else null
                val readLease=exactLease ?:lease(provider) ?:continue
                val providerMarket=when {
                    provider=="apple_music_web" && hint?.sourceProvider=="APPLE_MUSIC" -> hint?.storefront
                    provider=="itunes" && hint?.sourceProvider=="ITUNES" -> hint?.storefront
                    else -> null
                }?.takeIf { Regex("^[a-z]{2}$").matches(it) } ?:market
                val references=attempt {
                    when(provider) {
                        "apple_music_web" -> adapters.appleMusic(discoveryAnchor,providerMarket,
                            hint,allowEdition=exactLease!=null) { current(readLease) }
                        "itunes" -> adapters.itunes(discoveryAnchor,providerMarket,hint) { current(readLease) }
                        else -> emptyList()
                    }
                }.orEmpty()
                if(!current(readLease))continue
                if(references.size!=1 || references.single().reference.providerKey!=provider)failed(provider)
                else observed.add(readLease to references.single())
            }
            if(observed.isEmpty())continue
            // Hash the actual published URI again after remote discovery,
            // outside Room. No mutation of the audio or its publication state.
            val receipt=verifyLocal(context,ledger,entry,local)
            if(receipt==null || (hasCatalog && receipt.assetFingerprint!=local.fingerprint)) {
                unavailableReceipts++
                coverage.invalidate(local.asset.id)
                trace("receipt_unavailable_or_changed")
                observed.map { it.second.reference.providerKey }.distinct().forEach(::failed)
                continue
            }
            // If a retry targets another provider, the MB alias must remain
            // current. Re-establish it first when not already trusted.
            if("musicbrainz" !in local.completed && observed.none { it.second.reference.providerKey=="musicbrainz" })
                continue
            for((readLease,observation) in observed) {
                val reference=observation.reference
                if(!current(readLease))continue
                val success=attempt {
                    repository.persistAcquiredAlias(ledger,receipt,local.asset.id,local.fingerprint,
                        local.recording,anchor.musicBrainzId,reference,
                        requestHint=hint?.takeIf { it.catalog!=null },
                        providerObservation=observation) { current(readLease) }
                }==true
                if(success) {
                    linked++
                    coverage.linked(local.asset.id,reference.providerKey)
                    succeeded(reference.providerKey)
                } else if(current(readLease))failed(reference.providerKey)
            }
        }
        // Coverage uses only distinct receipt-verified assets in this window.
        // Report indexed and unresolved receipts separately; never imply global coverage.
        trace("pass_completed",attempted,linked,mapOf(
            "available_receipts" to entries.size.toString(),
            "visited_receipts" to visited.toString(),
            "unresolved_receipts" to unresolvedReceipts.toString(),
            "unavailable_receipts" to unavailableReceipts.toString(),
        )+coverage.metrics())
    }

    private suspend fun verifyLocal(context:Context,ledger:A3AcquisitionLedger,
        entry:A3AcquisitionLedger.Entry,local:Snapshot):A4PublishedAudioReceipt? = attempt {
        A4AndroidReceiptVerifier.verify(context,ledger,entry,local.asset.uri)
    }

    private suspend fun <T> attempt(action:suspend ()->T):T?=try {
        withTimeoutOrNull(PROVIDER_TIMEOUT) { action() }
    } catch(cancelled:CancellationException) {
        throw cancelled
    } catch(_:Exception) {
        null
    }

    private fun trace(phase:String,attempted:Int=0,linked:Int=0,
        coverage:Map<String,String> = emptyMap(),
    ) {
        runCatching {
            Diagnostics.event(category=DiagnosticCategory.CATALOG,name="acquired_identity_enrichment_v1",
                metadata=mapOf("phase" to phase,"attempted" to attempted.toString(),
                    "linked" to linked.toString())+coverage)
        }
    }
}

/** Durable per-receipt/provider backoff; no artist, path, URL or provider ID in this store. */
internal data class A4IdentityRetry(
    val fingerprint:String,
    val failures:Int=0,
    val nextAttemptMs:Long=0L,
) {
    fun isDue(now:Long):Boolean=now>=nextAttemptMs ||
        nextAttemptMs-now>MAX_DELAY
    fun afterFailure(now:Long):A4IdentityRetry {
        val next=(failures+1).coerceAtMost(5)
        val delay=minOf(MAX_DELAY,600_000L*(1L shl (next-1)))
        return copy(failures=next,nextAttemptMs=now+delay)
    }
    fun encode():String="$fingerprint|$failures|$nextAttemptMs"
    companion object {
        private const val MAX_DELAY=9_600_000L
        fun decode(raw:String?,fingerprint:String):A4IdentityRetry {
            val parts=raw?.split('|') ?:return A4IdentityRetry(fingerprint)
            if(parts.size!=3 || parts[0]!=fingerprint)return A4IdentityRetry(fingerprint)
            val failures=parts[1].toIntOrNull()?.takeIf { it in 0..5 } ?:return A4IdentityRetry(fingerprint)
            val time=parts[2].toLongOrNull()?.takeIf { it>=0L } ?:return A4IdentityRetry(fingerprint)
            return A4IdentityRetry(fingerprint,failures,time)
        }
    }
}

/** Per-pass measurements; a cached alias cannot count without a current
 * verified receipt. Invalidating an asset removes it from every numerator.
 */
internal class A4AcquiredCoverageWindow(private val providers:List<String>) {
    private val indexed=mutableSetOf<String>()
    private val verified=mutableSetOf<String>()
    private val trusted=providers.associateWith { mutableSetOf<String>() }
    fun indexed(asset:String) { indexed.add(asset) }
    fun verified(asset:String,completed:Set<String>) {
        indexed.add(asset)
        verified.add(asset)
        trusted.forEach { (provider,assets) ->
            if(provider in completed)assets.add(asset) else assets.remove(asset)
        }
    }
    fun linked(asset:String,provider:String) {
        if(asset in verified)trusted[provider]?.add(asset)
    }
    fun invalidate(asset:String) {
        verified.remove(asset)
        trusted.values.forEach { it.remove(asset) }
    }
    fun metrics():Map<String,String> = mapOf(
        "inspected_assets" to indexed.size.toString(),
        "verified_assets" to verified.size.toString(),
    )+trusted.map { (provider,assets) -> "trusted_"+provider to assets.size.toString() }
}
