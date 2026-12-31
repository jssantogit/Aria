package com.music.aria.data.catalog.metadata

import android.content.Context
import com.music.aria.ui.CatalogDecisionTrace
import java.io.IOException
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * The APK is the trust-anchor provisioning channel. The package of candidates
 * has no authority to replace that key. An APK update may rotate the anchor,
 * but never resets the durable generation/snapshot floor. An unconfigured
 * build stays unavailable; no fixture key or data is promoted.
 */
internal object MusicBrainzIndexAndroidRuntime {
    @Volatile private var configuration: Configuration? = null

    val configured: Boolean get() = configuration != null
    fun current(): Configuration? = configuration
    fun staticStatus(reason:String,fields:Map<String,String> = emptyMap()) {
        CatalogDecisionTrace.recordAggregate(mapOf("catalogProvider" to "musicbrainz","surface" to "GENRE","operation" to "aria_static_index","stage" to "channel","reason" to reason)+fields)
    }

    fun configure(context: Context) {
        val app = context.applicationContext
        val trust = MusicBrainzIndexPackageSource { name ->
            app.assets.open("musicbrainz-index-trust/$name")
        }
        val publicBytes = readMusicBrainzIndexFile(trust, "public.der", 512)
        val key = publicBytes?.let(::decodeMusicBrainzIndexTrustKey)
        configuration = key?.let { Configuration(app, it) }
        staticStatus(if(key==null)"trust_anchor_unavailable" else "trust_anchor_ready")
    }

    internal class Configuration(context: Context, val pinnedKey: PublicKey) {
        private val app = context.applicationContext
        internal fun artistCache()=AriaArtistProofCache(java.io.File(app.cacheDir,"aria-proof-v1"))
        val source = MusicBrainzIndexPackageSource { name ->
            app.assets.open("musicbrainz-index/$name")
        }
        // Only accessed after the dedicated runtime lease has been acquired,
        // from the IO dispatcher. No package or durable floor read at startup.
        val store by lazy {
            createMusicBrainzDurableBundleStore(app.noBackupFilesDir, pinnedKey)
        }
        val provisioner by lazy { MusicBrainzIndexPackageProvisioner(store, pinnedKey, source) }
        private val credentials by lazy { AriaIndexCredentialVault(app) }
        private val updates by lazy { MusicBrainzIndexUpdateCoordinator(store, pinnedKey) }

        private data class HintSnapshot(val sequence:Long,val revision:Long,val expiry:Long,val hints:AriaTrackHints?)
        @Volatile private var signedHints:HintSnapshot?=null
        @Synchronized private fun updateHints(channel:AriaStaticChannel,revision:Long,expiry:Long){
            if(AriaIndexCredentialVault.changes.value!=revision || (signedHints?.sequence?:0L)>channel.sequence)return
            signedHints=HintSnapshot(channel.sequence,revision,expiry,channel.trackHints)
        }
        fun trackHint(query:String):AriaTrackHint?{
            val snapshot=signedHints?:return AriaTrackHints.lookup(query)
            val now=System.currentTimeMillis()/1000L
            if(snapshot.revision!=AriaIndexCredentialVault.changes.value || now>=snapshot.expiry ||
                MusicBrainzIndexAndroidRuntime.current()!==this)return null
            // A signed empty snapshot intentionally suppresses all bundled suggestions.
            return if(snapshot.hints!=null)snapshot.hints.find(query,now) else AriaTrackHints.lookup(query)
        }
        private val staticUpdates by lazy { AriaStaticChannelUpdater(pinnedKey,AriaStaticChannelAndroidStore(app)) }
        private val staticRoots=object:LinkedHashMap<String,Pair<ByteArray,ByteArray>>(8,.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Pair<ByteArray,ByteArray>>?)=size>8
        }
        /** Refresh on entry after daily cooldown. Old signed generation remains authoritative on failure. */
        private data class StaticPrepared(val channel:AriaStaticChannel,val open:(String)->AriaPagedCatalogReader?,val permitted:()->Boolean)
        private val gatewayStale=java.util.concurrent.atomic.AtomicBoolean(false)
        private fun prepareStatic(isAuthorized:()->Boolean):StaticPrepared? {
            val origin=ariaGatewayOrigin()
            if(origin!=null){
                var credential=credentials.readGateway()?:run{MusicBrainzIndexAndroidRuntime.staticStatus("reader_credential_missing");return null}
                fun accountAllowed()=isAuthorized()&&credentials.currentGatewayAccount(credential)&&MusicBrainzIndexAndroidRuntime.current()===this
                if(!accountAllowed())return null
                val now=System.currentTimeMillis()/1000
                if(credential.session.needsRefresh(now)){
                    val renewal=AriaIndexGatewayClient(origin,::accountAllowed,
                        sessionRejected={credentials.invalidateGateway(credential)})
                    val refreshed=renewal.refresh(credential.session.refreshToken)
                    if(refreshed is AriaGatewayLoginResult.Success)
                        credential=credentials.refreshGateway(credential,refreshed.session,now)?:return null
                    // A temporary renewal failure may retain a still-valid access token. An
                    // expired access token must never be sent; the saved refresh credential
                    // can retry on later entry without exposing or retaining the password.
                }
                fun permitted()=accountAllowed()&&credentials.currentGateway(credential)
                if(!permitted())return null
                val client=AriaIndexGatewayClient(origin,::permitted,
                    channelChanged={gatewayStale.set(true)},sessionRejected={credentials.invalidateGateway(credential)},
                    observe=MusicBrainzIndexAndroidRuntime::staticStatus)
                val token=credential.session.token
                return prepareStaticTransport(credential.revision,::permitted,
                    discover={client.envelope(token)},asset={pin,cap->client.asset(token,pin,cap)},
                    ranges={p->client.ranges(token,p.packs)},expiry=credential.session.expiresAt,force=gatewayStale.getAndSet(false))
            }
            // Legacy development lane only; the owner gateway build never needs a GitHub PAT.
            val credential=credentials.read()?:run{MusicBrainzIndexAndroidRuntime.staticStatus("reader_credential_missing");return null}
            fun permitted()=isAuthorized()&&credentials.current(credential)&&MusicBrainzIndexAndroidRuntime.current()===this
            return prepareStaticTransport(credential.revision,::permitted,
                discover={AriaIndexReleaseClient(credential.token,::permitted).staticChannelEnvelope()},
                asset={pin,cap->AriaIndexReleaseClient(credential.token,::permitted).staticAsset(pin,cap)},
                ranges={p->AriaPagedAssetTransport(credential.token,::permitted,p.packs.mapValues{it.value.id},maxPackBytes=AriaStaticChannel.MAX_PACK)})
        }
        private fun prepareStaticTransport(revision:Long,permitted:()->Boolean,discover:()->ByteArray?,
            asset:(AriaPagedAssetPin,Int)->ByteArray?,ranges:(AriaStaticFamilyPin)->AriaPagedRangeSource,expiry:Long=Long.MAX_VALUE,force:Boolean=false):StaticPrepared?{
            if(!permitted()){MusicBrainzIndexAndroidRuntime.staticStatus("not_authorized");return null}
            fun open(channel:AriaStaticChannel,family:String):AriaPagedCatalogReader? {
                val p=channel.families[family]?:return null
                val cached=synchronized(staticRoots){staticRoots[p.rootSha]}
                val pair=cached?:run {
                    val bytes=asset(p.root,AriaStaticChannel.MAX_ROOT)?:run{MusicBrainzIndexAndroidRuntime.staticStatus("family_root_unavailable",mapOf("family" to family));return null}
                    val signature=asset(p.signature,80)?:run{MusicBrainzIndexAndroidRuntime.staticStatus("family_signature_unavailable",mapOf("family" to family));return null}
                    bytes to signature
                }
                val reader=AriaPagedCatalogReader.openV2(pair.first,pair.second,pinnedKey,channel.generation,family,p,ranges(p),permitted)?:run{MusicBrainzIndexAndroidRuntime.staticStatus("family_root_invalid",mapOf("family" to family));return null}
                if(permitted())synchronized(staticRoots){staticRoots[p.rootSha]=pair}
                return reader.takeIf{permitted()}
            }
            val channel=staticUpdates.prepare(android.os.SystemClock.elapsedRealtime(),revision,permitted,
                discover=discover,preflight={new->new.families.keys.all{family->
                    (open(new,family)?.probeV2()==true).also{ok->MusicBrainzIndexAndroidRuntime.staticStatus(
                        if(ok)"family_probe_ready" else "family_probe_failed",mapOf("family" to family))}
                }},force=force,observe={reason->MusicBrainzIndexAndroidRuntime.staticStatus(reason)})
                ?:run{MusicBrainzIndexAndroidRuntime.staticStatus("signed_channel_unavailable");return null}
            if(!permitted())return null
            updateHints(channel,revision,expiry)
            MusicBrainzIndexAndroidRuntime.staticStatus("signed_channel_ready",mapOf("sequence" to channel.sequence.toString()))
            return StaticPrepared(channel,{family->open(channel,family)},permitted)
        }
        fun prepareStaticMetadata(isAuthorized:()->Boolean):AriaStaticMetadataSession? {
            val p=prepareStatic(isAuthorized)?:return null
            return AriaStaticMetadataSession(p.channel.generation,p.open("catalog")?.access()?:return null,
                p.open("entities")?.access()?:return null,p.open("lookup")?.access()?:return null,p.permitted).takeIf{it.isCurrent()}
        }
        /** All authorial routes are read from the same authenticated channel.
         * Legacy roots and unsigned candidate packs cannot negotiate this feature. */
        fun prepareStaticAuthorial(isAuthorized:()->Boolean):AriaSignedAuthorialCatalog? {
            val p=prepareStatic(isAuthorized)?:return null
            val genre=p.open("genre")?:return null
            val revision=genre.authorialRevision?:return null
            val catalog=p.open("catalog")?.takeIf{it.authorialRevision==revision}?:return null
            val entity=p.open("entities")?.takeIf{it.authorialRevision==revision}?:return null
            return AriaSignedAuthorialCatalog(p.channel.generation,revision,
                genre.access(),catalog.access(),entity.access(),p.permitted).takeIf{it.isCurrent()}
        }
        fun prepareStaticGenre(isAuthorized:()->Boolean):AriaGenrePageSession? {
            val p=prepareStatic(isAuthorized)?:return null
            val channel=p.channel
            val reader=p.open("genre")?:return null
            val permitted=p.permitted
            return object:AriaAuthorialGenreSession{
                override fun authorial():AriaSignedAuthorialCatalog? {
                    val revision=reader.authorialRevision?:return null
                    val catalog=p.open("catalog")?.takeIf{it.authorialRevision==revision}?:return null
                    val entity=p.open("entities")?.takeIf{it.authorialRevision==revision}?:return null
                    return AriaSignedAuthorialCatalog(channel.generation,revision,reader.access(),catalog.access(),entity.access(),permitted).takeIf{it.isCurrent()}
                }
                override val editorialGenreV1=reader.editorialGenreV1
                override val discogsFormatV1=reader.discogsFormatV1
                override val homeHistoryWindow=reader.homeHistoryWindow
                override fun isCurrent()=permitted()
                override fun route(nativeId:String?,exactLabel:String?,kind:String):String?{
                    if(!permitted())return null
                    val id=nativeId?.let(channel.genreRoutes::get)?:exactLabel?.let(channel.genreRoutes::get)?:exactLabel?.lowercase(java.util.Locale.ROOT)?.let(channel.genreRoutes::get)?:run{MusicBrainzIndexAndroidRuntime.staticStatus("genre_route_unmapped");return null}
                    return "genre/$id/$kind"
                }
                override fun page(route:String,cursor:AriaPagedCursor?)=reader.page(route,cursor)
            }
        }

        /** Optional pinned development candidate; a normal APK has no pin. */
        fun preparePagedCandidate(isAuthorized: () -> Boolean): AriaPagedCandidateSession? {
            if (!isAuthorized()||ariaGatewayOrigin()!=null) return null
            val source = MusicBrainzIndexPackageSource { name -> app.assets.open("aria-paged-candidate/$name") }
            val pin = readMusicBrainzIndexFile(source, "pin.json", AriaPagedCandidatePin.MAX_PIN)
                ?.let(AriaPagedCandidatePin::parse) ?: return null
            val credential = credentials.read() ?: return null
            fun permitted() = isAuthorized() && credentials.current(credential) &&
                MusicBrainzIndexAndroidRuntime.current() === this
            if (!permitted()) return null
            return AriaPagedCandidateRelease(credential.token, ::permitted).open(pin, pinnedKey)
        }

        /** Local first, then a bounded optional private release check under the same lease. */
        fun prepareManifest(now: Long, maxAge: Long, isAuthorized: () -> Boolean): MusicBrainzVerifiedManifest? {
            fun observe(reason: String, fields: Map<String, String> = emptyMap()) =
                CatalogDecisionTrace.observeCurrent("index_manifest_prepare", reason, fields)
            if (!isAuthorized()) {
                observe("not_authorized")
                return null
            }
            val local = provisioner.currentManifest(now, maxAge, isAuthorized)
            if (!isAuthorized()) {
                observe("revoked_after_local_prepare")
                return null
            }
            observe(if (local == null) "local_manifest_unavailable" else "local_manifest_available",
                mapOf("localGeneration" to (local?.floor?.generation?.toString() ?: "none")))
            if(ariaGatewayOrigin()!=null)return local?.takeIf{isAuthorized()&&store.isCurrent(it.floor)}
            val credential = credentials.read() ?: run {
                observe("remote_check_not_configured")
                return local
            }
            fun permitted() = isAuthorized() && credentials.current(credential)
            if (!permitted()) {
                observe("remote_credential_not_current")
                return local?.takeIf { isAuthorized() && store.isCurrent(it.floor) }
            }
            val checkedAt = credentials.lastSuccessfulCheck(credential)
            if (local != null && checkedAt != null && now - checkedAt in 0L until 86400L) {
                observe("remote_check_cooldown",
                    mapOf("lastSuccessfulCheck" to checkedAt.toString()))
                return local.takeIf { isAuthorized() && store.isCurrent(it.floor) }
            }
            val refreshed = updates.refresh(
                now, maxAge, android.os.SystemClock.elapsedRealtime(), credential.revision,
                isAuthorized = ::permitted,
                discover = { AriaIndexReleaseClient(credential.token, ::permitted).latest() },
            )?.takeIf { permitted() && store.isCurrent(it.floor) }
            if (refreshed != null && permitted()) credentials.recordSuccessfulCheck(credential, now)
            observe(if (refreshed == null) "remote_update_unavailable" else "remote_update_available",
                mapOf("remoteGeneration" to (refreshed?.floor?.generation?.toString() ?: "none")))
            val fallback = refreshed ?: (store.readCurrent(now, maxAge, isAuthorized)
                as? MusicBrainzManifestBundleAdmission.Available)?.manifest
                ?.takeIf { isAuthorized() && store.isCurrent(it.floor) }
            observe(when {
                refreshed != null -> "remote_manifest_selected"
                fallback != null -> "local_manifest_retained"
                else -> "no_manifest_available"
            })
            return fallback?.takeIf { isAuthorized() && store.isCurrent(it.floor) }
        }

    }
}

/** Require the named NIST P-256 curve, not just an arbitrary 256-bit EC field. */
internal fun decodeMusicBrainzIndexTrustKey(bytes: ByteArray): PublicKey? = try {
    if (bytes.size !in 1..512) null else {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as? ECPublicKey
        val expected = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        key?.takeIf { it.params.curve == expected.curve &&
            it.params.generator == expected.generator && it.params.order == expected.order &&
            it.params.cofactor == expected.cofactor }
    }
} catch (_: java.security.GeneralSecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
