package com.music.aria.acquisition.a0

import java.text.Normalizer
import java.util.Locale

/**
 * Bounded equivalence of declarations, NOT recordings or bytes.
 * The caller must independently establish eligibility for every candidate.
 * A harmless leading track number may differ from an unnumbered filename,
 * but an unnumbered claim cannot bridge 01 and 02. No score, peer speed,
 * album title, byte size alone, or different codec proves equivalence.
 */
internal object A0V2ClaimEquivalence {
    private val prefix=Regex("^([0-9]{1,3})[ ._-]+")
    private data class Name(val number:Int?,val remainder:String)
    private fun name(raw:String,protected:Set<String>):Name {
        val value=Normalizer.normalize(raw,Normalizer.Form.NFC).trim().lowercase(Locale.ROOT)
        val match=prefix.find(value) ?:return Name(null,value)
        val digits=match.groupValues[1]
        val number=digits.toIntOrNull()?.takeIf { it in 1..999 } ?:return Name(null,value)
        if(digits in protected || number.toString() in protected)return Name(null,value)
        val remainder=value.substring(match.value.length)
        return if(remainder.isBlank())Name(null,value) else Name(number,remainder)
    }
    private data class Prepared(
        val exactName:String,val name:Name,val format:String,val size:Long,
        val duration:Int?,val rate:Int?,val sample:Int?,val depth:Int?,
    )
    private fun protectedNumbers(intent:A0CanonicalAcquisitionIntent)=
        (listOf(intent.title,intent.requestedAlbum.orEmpty())+intent.artistCredits)
            .flatMap(A0CandidateRank::tokens).filter { it.all(Char::isDigit) }
            .flatMap { listOfNotNull(it,it.toIntOrNull()?.toString()) }.toSet()

    private fun prepare(claim:A0CandidateClaimClusters.Claim,protected:Set<String>)=
        Prepared(Normalizer.normalize(claim.filename,Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT),name(claim.filename,protected),
            claim.format.lowercase(Locale.ROOT),claim.sizeBytes,claim.durationSeconds,
            claim.bitrateKbps,claim.sampleRateHz,claim.bitDepth)

    private fun compatible(a:Prepared,b:Prepared):Boolean {
        if(a.format!=b.format || a.size!=b.size || a.duration!=b.duration ||
            a.rate!=b.rate || a.sample!=b.sample || a.depth!=b.depth)return false
        // Preserve sameClaim's NFKC equality before the narrower NFC
        // track-prefix exception, including null-duration exact claims.
        if(a.exactName==b.exactName)return true
        return a.duration!=null && a.name.remainder==b.name.remainder &&
            (a.name.number==b.name.number || a.name.number==null || b.name.number==null)
    }
    fun compatible(intent:A0CanonicalAcquisitionIntent,a:A0CandidateClaimClusters.Claim,
        b:A0CandidateClaimClusters.Claim):Boolean {
        val protected=protectedNumbers(intent)
        return compatible(prepare(a,protected),prepare(b,protected))
    }
    fun allCompatible(intent:A0CanonicalAcquisitionIntent,claims:List<A0CandidateClaimClusters.Claim>):Boolean {
        if(claims.isEmpty() || claims.size>512)return false
        // Normalize each declaration once instead of repeating Unicode and
        // target tokenization for every pair. Do NOT collapse nontransitive
        // numbering or compatibility-normalized spelling into a single key.
        val protected=protectedNumbers(intent)
        val prepared=claims.map { prepare(it,protected) }
        for(i in prepared.indices)for(j in 0 until i)
            if(!compatible(prepared[i],prepared[j]))return false
        return true
    }
}
