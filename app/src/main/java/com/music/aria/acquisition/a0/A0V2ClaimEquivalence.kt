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
    fun compatible(intent:A0CanonicalAcquisitionIntent,a:A0CandidateClaimClusters.Claim,
        b:A0CandidateClaimClusters.Claim):Boolean {
        if(A0CandidateClaimClusters.sameClaim(a,b))return true
        if(a.format.lowercase(Locale.ROOT)!=b.format.lowercase(Locale.ROOT) ||
            a.sizeBytes!=b.sizeBytes || a.durationSeconds==null ||
            a.durationSeconds!=b.durationSeconds || a.bitrateKbps!=b.bitrateKbps ||
            a.sampleRateHz!=b.sampleRateHz || a.bitDepth!=b.bitDepth)return false
        val protected=(listOf(intent.title,intent.requestedAlbum.orEmpty())+intent.artistCredits)
            .flatMap(A0CandidateRank::tokens).filter { it.all(Char::isDigit) }
            .flatMap { listOfNotNull(it,it.toIntOrNull()?.toString()) }.toSet()
        val first=name(a.filename,protected)
        val second=name(b.filename,protected)
        return first.remainder==second.remainder &&
            (first.number==second.number || first.number==null || second.number==null)
    }
    fun allCompatible(intent:A0CanonicalAcquisitionIntent,claims:List<A0CandidateClaimClusters.Claim>):Boolean {
        if(claims.isEmpty() || claims.size>512)return false
        // Every pair, not representative-only clustering. Bounded by the
        // existing 512 observation limit; exits on the first contradiction.
        for(i in claims.indices)for(j in 0 until i)
            if(!compatible(intent,claims[i],claims[j]))return false
        return true
    }
}
