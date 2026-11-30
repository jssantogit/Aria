package com.music.aria.acquisition.a0

/**
 * Independent shadow gate for metadata read from the staged audio itself.
 * Embedded tags are untrusted assertions, not acoustic identification.
 * Filename/folder evidence must never be substituted for missing tags.
 * Neither a compatible result nor an observed SHA authenticates a master.
 */
internal object A0V2ReceivedIdentityGate {
    enum class Status { COMPATIBLE_TAGS_UNVERIFIED, INCONCLUSIVE, REJECT }
    enum class Reason { NO_TAGS, INVALID_TAG, TITLE_MISSING, TITLE_CONFLICT,
        ARTIST_MISSING, ARTIST_CONFLICT, ALBUM_MISSING, ALBUM_CONFLICT,
        VERSION_UNCONFIRMED, EXACT_EDITION_UNPROVEN }
    class Tags(val title:String?,val artist:String?,val album:String?) {
        override fun toString()="ReceivedTags(redacted)"
    }
    data class Assessment(val status:Status,val reasons:Set<Reason>) {
        val authorizesPublication:Boolean get()=false
        val provesRecordingIdentity:Boolean get()=false
    }
    fun assess(intent:A0CanonicalAcquisitionIntent,tags:Tags?):Assessment {
        if(tags==null)return Assessment(Status.INCONCLUSIVE,setOf(Reason.NO_TAGS))
        val missing=linkedSetOf<Reason>()
        val conflicts=linkedSetOf<Reason>()
        fun valid(value:String?)=value==null || (value.length<=512 &&
            !value.any(Char::isISOControl) && A0CandidateRank.safeDisplayName(value)==value)
        if(!listOf(tags.title,tags.artist,tags.album).all(::valid))
            return Assessment(Status.REJECT,setOf(Reason.INVALID_TAG))
        fun match(expected:String,observed:String?,alias:String?,absent:Reason,conflict:Reason) {
            val actual=A0CandidateRank.tokens(observed.orEmpty())
            val canonical=A0CandidateRank.tokens(expected)
            val alternative=alias?.let(A0CandidateRank::tokens).orEmpty()
            when {
                actual.isEmpty() || canonical.isEmpty() -> missing.add(absent)
                actual!=canonical && (alternative.isEmpty() || actual!=alternative) -> conflicts.add(conflict)
            }
        }
        match(intent.title,tags.title,A0CjkTitleAliases.latinAlias(intent.title),
            Reason.TITLE_MISSING,Reason.TITLE_CONFLICT)
        // A complete explicit credit is required. A multi-credit request
        // cannot be reduced to the first artist or to a bag of tokens.
        val credit=intent.artistCredits.joinToString(" ")
        match(credit,tags.artist,intent.artistCredits.singleOrNull()?.let(A0ArtistCreditAliases::latinAlias),
            Reason.ARTIST_MISSING,Reason.ARTIST_CONFLICT)
        if(intent.requestedAlbum!=null)
            match(intent.requestedAlbum,tags.album,null,Reason.ALBUM_MISSING,Reason.ALBUM_CONFLICT)
        // Typed version requests need an independent positive version check.
        // The first tag contract cannot certify them, even if strings match.
        if(intent.requestedVersion.isNotEmpty())missing.add(Reason.VERSION_UNCONFIRMED)
        if(intent.strictExactRelease)missing.add(Reason.EXACT_EDITION_UNPROVEN)
        return Assessment(when {
            conflicts.isNotEmpty()->Status.REJECT
            missing.isNotEmpty()->Status.INCONCLUSIVE
            else->Status.COMPATIBLE_TAGS_UNVERIFIED
        },(conflicts+missing).toSet())
    }
}
