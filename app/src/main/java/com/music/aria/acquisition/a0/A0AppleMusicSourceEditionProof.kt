package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway
import com.music.aria.data.providers.ProviderCallResult
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import kotlinx.coroutines.CancellationException
import java.util.Collections
import com.music.aria.download.A4CatalogAcquisitionReference
import com.music.aria.download.A4CatalogAcquisitionReferences

/**
 * Native AMS identity and exact album membership, independent of any MBID.
 * This is a catalog observation only, not a download/transfer authorization.
 * A later optional crosswalk must not be necessary to represent this edition.
 */
internal class A0AppleMusicSourceEditionProof private constructor(
    internal val evidenceLease:ProviderReadLease,
    private val current:()->Boolean,
) {
    data class Slot(
        val key:String,
        val albumKey:String,
        val title:String,
        val artist:String,
        val disc:Int,
        val track:Int,
        val durationMs:Long,
        val isrc:String?,
    ) {
        override fun toString()="NativeAppleSlot(redacted)"
    }
    data class Edition internal constructor(
        val key:String,
        val storefront:String,
        val title:String,
        val artist:String,
        val releaseDate:String?,
        val upc:String?,
        val slots:List<Slot>,
        val genres:List<String> = emptyList(),
        val releaseType:String?=null,
    ) {
        // Apple's terminal type annotation is display decoration, not an
        // alternate album title or version. Keep the original in the proof.
        val albumTitle:String get()=title.replace(Regex("(?i)\\s+[-–—]\\s+(?:Single|EP)$"),"")
            .trim().ifBlank { title }
        fun reference(slot:Slot):A4CatalogAcquisitionReference = A4CatalogAcquisitionReferences.classified(
            A4CatalogAcquisitionReference(slot.title,slot.artist,albumTitle,artist,slot.durationMs,
                slot.track,slot.disc,slots.any { it.disc>1 },releaseType,releaseDate,null,
                genres=genres,trackArtistNames=listOf(slot.artist),albumArtistNames=listOf(artist)),
            genres.map { it to 1 })
        override fun toString()="NativeAppleEdition(redacted)"
    }

    private var revoked=false
    private var retained:Edition?=null

    @Synchronized
    fun isCurrent():Boolean {
        if(revoked)return false
        val valid=try {
            evidenceLease.isCurrent() && current() && evidenceLease.isCurrent()
        } catch(cancelled:CancellationException) {
            revoked=true
            throw cancelled
        } catch(_:Exception) { false }
        if(!valid)revoked=true
        return valid
    }

    /** Production-owned native read. No MusicBrainz endpoint or lease. */
    suspend fun observe(gateway:AppleMusicWebEditorialGateway,
        storefront:String,albumId:String,diagnosticScope:Int=0):Edition? {
        val phase=A0AcquisitionDiagnostics.Phase.SOURCE_READ_RESULT
        fun report(reason:A0AcquisitionDiagnostics.AdmissionReason,count:Int=-1) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,phase,reason,count=count)
        }
        A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_READ_START)
        if(!isCurrent()) {
            report(A0AcquisitionDiagnostics.AdmissionReason.AUTHORIZATION_REVOKED); return null
        }
        val result=try { (gateway.album(albumId,storefront) as? ProviderCallResult.Success)?.value }
        catch(cancelled:CancellationException) {
            report(A0AcquisitionDiagnostics.AdmissionReason.PREPARATION_CANCELLED); throw cancelled
        } catch(error:Exception) {
            A0AcquisitionDiagnostics.emit(diagnosticScope,phase,A0AcquisitionDiagnostics.fault(error)); null
        }
        if(result==null) {
            report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_READ_FAILED); return null
        }
        if(!isCurrent() || result.provider!=BuiltInProviderKeys.APPLE_MUSIC_WEB ||
            result.capability!=ProviderCapability.EDITORIAL_DISCOGRAPHY ||
            result.storefront!=storefront) {
            report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_WRONG_RESPONSE); return null
        }
        val raw=(result.outcome as? AppleMusicWebOutcome.Complete)?.value
        val edition=project(storefront,albumId,result.outcome)
        if(edition==null) {
            val observation=raw?.nativeTrackObservation
            A0AcquisitionDiagnostics.detail(diagnosticScope,phase,
                stage=A0AcquisitionDiagnostics.AdmissionReason.SOURCE_INCOMPLETE,
                count=raw?.identity?.trackCount ?: -1,otherCount=observation?.convertedRows ?: -1)
        } else report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_READY,edition.slots.size)
        return edition
    }

    @Synchronized
    fun project(storefront:String,albumId:String,
        outcome:AppleMusicWebOutcome<AppleMusicWebAlbum>):Edition? {
        if(!isCurrent())return null
        val album=exactAlbum(storefront,albumId,outcome,requireBarcode=false)
        val edition=album?.let { source ->
            val identity=source.identity
            Edition(identity.scopedId,storefront,identity.title,checkNotNull(identity.artistName),
                identity.releaseDate,identity.upc,
                Collections.unmodifiableList(source.tracks.map { row ->
                    Slot(row.scopedId,identity.scopedId,row.title,checkNotNull(row.artistName),
                        checkNotNull(row.discNumber),checkNotNull(row.trackNumber),
                        checkNotNull(row.durationMillis),row.isrc)
                }), Collections.unmodifiableList(identity.genreNames.toList()),
                when {
                    identity.title.endsWith(" - EP",true) -> "EP"
                    identity.title.endsWith(" - Single",true) || identity.isSingle==true -> "Single"
                    identity.isSingle==false -> "Album"
                    else -> null
                })
        }
        if(edition==null || !isCurrent() || retained?.let { it!=edition }==true) {
            revoked=true
            return null
        }
        retained=edition
        return edition
    }

    companion object {
        private val market=Regex("^[a-z]{2}$")
        private val nativeId=Regex("^[1-9][0-9]{0,11}$")
        private val barcode=Regex("^[0-9]{8,14}$")
        private fun safeText(value:String?)=value!=null && value.isNotBlank() &&
            value.length<=180 && value==value.trim() &&
            value.none { it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt() }

        fun open(gate:ProviderPolicyGate?,current:()->Boolean):A0AppleMusicSourceEditionProof? {
            val lease=ProviderReadLease.acquire(gate,listOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB
            )) ?:return null
            return A0AppleMusicSourceEditionProof(lease,current).takeIf { it.isCurrent() }
        }

        /**
         * Exact raw membership is required in both native-only and optional
         * crosswalk paths. UPC is required only for barcode discovery.
         */
        internal fun exactAlbum(storefront:String,albumId:String,
            outcome:AppleMusicWebOutcome<AppleMusicWebAlbum>,
            requireBarcode:Boolean):AppleMusicWebAlbum? {
            if(!market.matches(storefront) || !nativeId.matches(albumId))return null
            val album=(outcome as? AppleMusicWebOutcome.Complete)?.value ?:return null
            val identity=album.identity
            val rows=album.tracks.toList()
            val count=identity.trackCount ?:return null
            val raw=album.nativeTrackObservation ?:return null
            if(identity.kind!=AppleMusicWebKind.ALBUM || identity.id!=albumId ||
                identity.storefront!=storefront || !safeText(identity.title) ||
                !safeText(identity.artistName) || (requireBarcode && !barcode.matches(identity.upc.orEmpty())) ||
                album.possiblyTruncated || count !in 1..64 || rows.size!=count ||
                raw.declaredTracks!=count || raw.rawRows!=count || raw.convertedRows!=count || !raw.terminal ||
                rows.map { it.scopedId }.distinct().size!=count ||
                rows.map { it.discNumber to it.trackNumber }.distinct().size!=count ||
                rows.any { row ->
                    row.kind!=AppleMusicWebKind.SONG || row.storefront!=storefront ||
                    !nativeId.matches(row.id) || row.albumId?.let { it!=albumId }==true ||
                    !safeText(row.title) || !safeText(row.artistName) ||
                    (row.discNumber ?:0)<=0 || (row.trackNumber ?:0)<=0 ||
                    (row.durationMillis ?:0L) !in 1L..86_400_000L
                })return null
            fun freeze(item:AppleMusicWebItem)=item.copy(
                artworkUrl=null,previewUrl=null,editorialTallHeroUrl=null,
                editorialMotionUrl=null,editorialMotionFallbackUrl=null,
                genreNames=if(requireBarcode)emptyList() else Collections.unmodifiableList(item.genreNames.toList()))
            return album.copy(identity=freeze(identity),
                tracks=rows.sortedWith(compareBy({it.discNumber},{it.trackNumber})).map(::freeze),
                artists=emptyList())
        }
    }
}
