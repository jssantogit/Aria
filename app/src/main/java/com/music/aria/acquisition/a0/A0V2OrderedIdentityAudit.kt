package com.music.aria.acquisition.a0

import com.music.aria.acquisition.a0.A0V2SelectionPolicy.Signal

/**
 * Independent strict label comparator for the next V2 calibration.
 * No legacy rank or score, no fuzzy token inclusion, no network.
 * An exact label is still only a declaration, not audio authenticity.
 * This comparator is not wired into the running live or production policy.
 */
internal object A0V2OrderedIdentityAudit {
    enum class Basis { EXPLICIT_CREDIT, NEARBY_DIRECTORY, TITLE_ONLY, UNRESOLVED, INVALID }
    data class Result(val title:Signal,val artist:Signal,val basis:Basis)
    private val separator=Regex("\\s+[-–—]\\s+")
    private val prefix=Regex("^([0-9]{1,3})[ ._-]+")
    private val discTrack=Regex("^(?:0[1-9](?:0[1-9]|[1-9][0-9])|(?:0[1-9]|[1-9][0-9])[xX](?:0[1-9]|[1-9][0-9]))[ ._-]+")
    private fun tokens(s:String)=A0CandidateRank.tokens(s)
    private fun valid(s:String)=s.length<=4096 && !s.any(Char::isISOControl) &&
        A0CandidateRank.safeDisplayName(s)==s

    fun evaluate(intent:A0CanonicalAcquisitionIntent,filename:String,remotePath:String):Result {
        if(!valid(filename) || !valid(remotePath) || filename.isBlank() ||
            '/' in filename || '\\' in filename)
            return Result(Signal.CONTRADICTED,Signal.UNKNOWN,Basis.INVALID)
        val titleForms=listOfNotNull(intent.title,A0CjkTitleAliases.latinAlias(intent.title))
            .map(::tokens).filter { it.isNotEmpty() }.distinct()
        val credit=intent.artistCredits.joinToString(" ")
        val artistForms=listOfNotNull(credit,intent.artistCredits.singleOrNull()?.let(A0ArtistCreditAliases::latinAlias))
            .map(::tokens).filter { it.isNotEmpty() }.distinct()
        if(titleForms.isEmpty() || artistForms.isEmpty())
            return Result(Signal.UNKNOWN,Signal.UNKNOWN,Basis.UNRESOLVED)
        val protected=(titleForms.flatten()+artistForms.flatten()+tokens(intent.requestedAlbum.orEmpty())).toSet()
        val raw=filename.substringBeforeLast('.',filename)
        // Prefer the untouched stem. Strip at most one bounded leading
        // track/disc marker, never any canonical numeric token.
        val marker=discTrack.find(raw) ?:prefix.find(raw)
        val markerTokens=marker?.value?.let(::tokens).orEmpty()
        val canStrip=marker!=null && markerTokens.isNotEmpty() &&
            markerTokens.none { it in protected || (it.toIntOrNull()?.toString() in protected) }
        val stems=if(canStrip)listOf(raw,raw.substring(checkNotNull(marker).value.length)) else listOf(raw)
        val folders=remotePath.replace('\\','/').split('/').dropLast(1).takeLast(3).map(::tokens)
        val album=tokens(intent.requestedAlbum.orEmpty())
        val leaf=folders.lastOrNull().orEmpty()
        val parent=folders.getOrNull(folders.size-2).orEmpty()
        // Directory evidence only when exact and immediately relevant.
        // No matching credit across unrelated ancestors or decorated folders.
        val directory=artistForms.any { artist ->
            leaf==artist || (album.isNotEmpty() &&
                (leaf==artist+album || (leaf==album && parent==artist)))
        }
        // Check full title first: title can itself contain a spaced dash.
        if(stems.any { tokens(it) in titleForms })
            return Result(Signal.SUPPORTED,if(directory)Signal.SUPPORTED else Signal.UNKNOWN,
                if(directory)Basis.NEARBY_DIRECTORY else Basis.TITLE_ONLY)
        for(stem in stems) {
            val parts=stem.split(separator,limit=2)
            if(parts.size!=2)continue
            val left=tokens(parts[0])
            val right=tokens(parts[1])
            if(right in titleForms && left in artistForms)
                return Result(Signal.SUPPORTED,Signal.SUPPORTED,Basis.EXPLICIT_CREDIT)
            if(right in titleForms && left.isNotEmpty() && !left.all { it.all(Char::isDigit) })
                return Result(Signal.SUPPORTED,Signal.CONTRADICTED,Basis.EXPLICIT_CREDIT)
            if(left in artistForms && right.isNotEmpty())
                return Result(Signal.UNKNOWN,Signal.SUPPORTED,Basis.EXPLICIT_CREDIT)
        }
        return Result(Signal.UNKNOWN,Signal.UNKNOWN,Basis.UNRESOLVED)
    }
}
