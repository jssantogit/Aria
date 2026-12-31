package com.music.aria.ui

import java.text.Normalizer
import java.util.Locale
import com.music.aria.data.catalog.metadata.applePublicAlbumWorkKey

internal enum class AriaSearchType { ARTIST, ALBUM, TRACK, PLAYLIST, CATEGORY }
internal enum class AriaReferenceCatalog { AMS, SPOTIFY, YOUTUBE_MUSIC }
internal enum class AriaIdentityProof { EXACT_NATIVE_LINK, CONCORDANT_RECORDING_ISRC, EXACT_EDITION_UPC, CONCORDANT_OFFICIAL_DISCOGRAPHY, CONCORDANT_OFFICIAL_EDITION, CONCORDANT_OFFICIAL_ALBUM_AUDIO, CONCORDANT_OFFICIAL_RECORDING_OCCURRENCE, OFFICIAL_SOURCE_EDITION, NAME_ONLY }
internal data class AriaReferenceClaim(
    val catalog:AriaReferenceCatalog,val nativeId:String,val canonicalIdentity:String,
    val proof:AriaIdentityProof,val officialCreditAndEdition:Boolean=false,
)
internal enum class AriaCatalogConfidence { CONSENSUS, VERIFIED_SINGLE, UNVERIFIED }
/** Counts independent trusted catalog families, not storefronts or multiple
 * editions of the same source. A single official edition may remain valid
 * without claiming exclusivity or merging with a different version. */
internal fun ariaCatalogConfidence(identity:String?,claims:List<AriaReferenceClaim>):AriaCatalogConfidence {
    if(identity.isNullOrBlank())return AriaCatalogConfidence.UNVERIFIED
    val eligible=claims.filter{it.canonicalIdentity==identity&&it.nativeId.isNotBlank()&&
        it.proof!=AriaIdentityProof.NAME_ONLY}
    val groups=eligible.groupBy{it.catalog}.filterValues{rows->rows.map{it.nativeId}.distinct().size==1}
    if(groups.size>=2)return AriaCatalogConfidence.CONSENSUS
    if(groups.size==1&&groups.values.flatten().any{it.officialCreditAndEdition&&
        it.proof in setOf(AriaIdentityProof.EXACT_NATIVE_LINK,AriaIdentityProof.OFFICIAL_SOURCE_EDITION,
            AriaIdentityProof.EXACT_EDITION_UPC)})return AriaCatalogConfidence.VERIFIED_SINGLE
    return AriaCatalogConfidence.UNVERIFIED
}
/** All identity keys are upstream verified, typed source IDs or exact
 * canonical joins. A name, title or popularity score is never an identity. */
internal data class AriaSearchCandidate(
    val key:String,val type:AriaSearchType,val title:String,val credit:String="",
    val canonicalIdentity:String?=null,
    val artistIdentities:Set<String> = emptySet(),
    val official:Boolean=false,
    val verifiedArtist:Boolean=false,
    val sourceRank:Int=0,
    val precisionAnchor:Boolean=false,
    val catalogClaims:List<AriaReferenceClaim> = emptyList(),
)
internal data class AriaSearchRanked(val item:AriaSearchCandidate,val band:Int,val reason:String)
internal data class AriaSearchDecision(val ranked:List<AriaSearchRanked>,val rejected:List<String>,val artistIntent:String?)
internal fun ariaSearchFold(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKD)
    .replace(Regex("\\p{M}+"),"").lowercase(Locale.ROOT)
    .replace("æ","ae").replace("ß","ss").replace("ø","o")
    .replace(Regex("[^\\p{L}\\p{N}]+")," ").trim()
private fun phrase(s:String,q:String)=q.isNotBlank()&&" $s ".contains(" $q ")
private fun tokenPrefix(s:String,q:String)=q.length>=4&&s.split(' ').zip(q.split(' ')).let{
    val a=s.split(' ');val b=q.split(' ');a.size>=b.size&&b.indices.all{i->if(i==b.lastIndex)a[i].startsWith(b[i]) else a[i]==b[i]}
}
private fun normalizedArtist(s:String)=ariaSearchFold(s).removePrefix("the ")
private fun oneEdit(a:String,b:String):Boolean{
    if(a.length<5||b.length<5||kotlin.math.abs(a.length-b.length)>1)return false
    var i=0;var j=0;var edits=0
    while(i<a.length&&j<b.length){
        if(a[i]==b[j]){i++;j++;continue}
        if(++edits>1)return false
        if(a.length==b.length){
            if(i+1<a.length&&j+1<b.length&&a[i]==b[j+1]&&a[i+1]==b[j]){i+=2;j+=2}
            else{i++;j++}
        }else if(a.length>b.length)i++ else j++
    }
    if(i<a.length||j<b.length)edits++
    return edits<=1
}
private fun sameWork(a:String,b:String)=a==b||a.replace(" ","")==b.replace(" ","")
private fun identity(x:AriaSearchCandidate):String = x.type.name+"|"+(x.canonicalIdentity?:x.key)

/** Intent-aware precision policy prepared for evaluation. No relevance label,
 * known test title, provider-specific whitelist or hidden popularity used.
 * For an exact proven artist intent, only actually linked official works
 * qualify in Top Results, even if the title does not contain the query. */
internal fun rankAriaSearch(query:String,candidates:List<AriaSearchCandidate>,topResults:Boolean=true,
    committedPrefix:List<String> = emptyList(),requireCatalogConsensus:Boolean=true):AriaSearchDecision{
    val q=ariaSearchFold(query);if(q.isBlank())return AriaSearchDecision(emptyList(),candidates.map{it.key},null)
    data class Text(val item:AriaSearchCandidate,val title:String,val credit:String,val work:String)
    val validated=candidates.filter{!requireCatalogConsensus||it.type==AriaSearchType.CATEGORY||
        ariaCatalogConfidence(it.canonicalIdentity,it.catalogClaims)!=AriaCatalogConfidence.UNVERIFIED}
    val rows=validated.distinctBy{it.key}.map{Text(it,ariaSearchFold(it.title),ariaSearchFold(it.credit),
        ariaSearchFold(applePublicAlbumWorkKey(it.title)))}
    val anchors=rows.filter{it.item.type==AriaSearchType.ARTIST&&it.item.verifiedArtist&&
        it.item.canonicalIdentity!=null&&sameWork(normalizedArtist(it.title),normalizedArtist(q))}
        .mapNotNull{it.item.canonicalIdentity}.distinct()
    val anchor=anchors.singleOrNull()?.takeIf{topResults}
    val typedArtist=anchors.singleOrNull()?.takeUnless{topResults}
    val compounds=rows.filter{it.item.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)&&it.credit.isNotBlank()}
        .flatMap{r->listOf(r.title,r.work).distinct().filter{w->q in setOf("$w ${r.credit}","${r.credit} $w")}.map{w->r.credit to w}}
        .distinct()
    val compound=compounds.singleOrNull()
    // A credited work may be searched by a real title prefix. Resolve the
    // artist portion against a unique CURRENT verified identity, then only
    // rank confirmed works actually credited to that group. Never expand
    // arbitrary name/text matches into public results.
    val verifiedCompound=rows.filter{it.item.type==AriaSearchType.ARTIST&&it.item.verifiedArtist&&it.item.canonicalIdentity!=null}
        .mapNotNull{artist->
            val term=when{
                q.startsWith(artist.title+" ")->q.removePrefix(artist.title+" ")
                q.endsWith(" "+artist.title)->q.removeSuffix(" "+artist.title)
                else->return@mapNotNull null
            }
            val identity=artist.item.canonicalIdentity!!
            if(term.isBlank()||rows.none{work->work.item.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)&&
                work.item.official&&identity in work.item.artistIdentities&&
                (work.title==term||work.work==term||tokenPrefix(work.title,term)||tokenPrefix(work.work,term)||
                    work.item.type==AriaSearchType.ALBUM&&(phrase(work.title,term)||phrase(work.work,term))||
                    ariaSearchFold(work.item.title.replace(Regex("""(?i)\s+-\s+(single|ep)$"""),"").replace(Regex("""\s*\([^()]{1,80}\)\s*$"""),""))==term)})null
            else identity to term
        }.distinct().singleOrNull()
    val exactLexical=rows.any{sameWork(it.title,q)||sameWork(it.work,q)}
    fun rank(r:Text):AriaSearchRanked?{
        val x=r.item;val title=r.title;val credit=r.credit;val work=r.work
        fun hit(b:Int,why:String)=AriaSearchRanked(x,b,why)
        if(anchor!=null){
            if(x.type==AriaSearchType.ARTIST&&x.canonicalIdentity==anchor)return hit(0,"verified_artist_intent")
            if(x.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)&&x.official&&anchor in x.artistIdentities)
                return hit(if(x.type==AriaSearchType.TRACK)1 else 2,"official_work_of_verified_artist")
            // A playlist is not a work or a direct artist credit. Only a
            // separately proved artist membership can admit it later.
            return null
        }
        if(x.type==AriaSearchType.ARTIST){
            if(sameWork(normalizedArtist(title),normalizedArtist(q)))return hit(0,"exact_artist_name")
            if(tokenPrefix(title,q)||phrase(title,q)&&q.length>=5)return hit(3,"artist_phrase")
            if(!exactLexical&&oneEdit(title,q))return hit(6,"bounded_typo")
            return null
        }
        if(typedArtist!=null&&x.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)){
            // In a typed work tab, the literal work title is still a real
            // alternate intent. Otherwise a same-name credit is insufficient:
            // the work must be linked to the confirmed artist identity.
            if(sameWork(title,q)||sameWork(work,q))return hit(0,"exact_title")
            if(x.official&&typedArtist in x.artistIdentities)return hit(1,"official_work_of_verified_typed_artist")
            return null
        }
        if(verifiedCompound!=null&&x.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)){
            val (artist,term)=verifiedCompound
            if(x.official&&artist in x.artistIdentities){
                if(title==term||work==term)return hit(0,"verified_exact_work_and_artist")
                val variantBase=ariaSearchFold(x.title.replace(Regex("""(?i)\s+-\s+(single|ep)$"""),"")
                    .replace(Regex("""\s*\([^()]{1,80}\)\s*$"""),""))
                if(variantBase==term&&variantBase!=title)return hit(1,"verified_official_work_version")
                if(tokenPrefix(title,term)||tokenPrefix(work,term))return hit(1,"verified_work_prefix_and_artist")
                if(x.type==AriaSearchType.ALBUM&&(phrase(title,term)||phrase(work,term)))return hit(2,"verified_album_title_phrase_and_artist")
            }
            if(title==q)return hit(4,"literal_title_alternative")
            return null
        }
        if(compound!=null&&x.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM)){
            val (artist,term)=compound
            if(credit==artist&&(title==term||work==term||q in setOf("$title $credit","$credit $title")))return hit(0,"exact_work_and_credit")
            if(credit==artist&&(phrase(title,term)||phrase(work,term)))return hit(2,"same_credited_work_variant")
            // Literal exact title remains a possible legitimate alternate
            // interpretation, but no same-artist unrelated works flood it.
            if(title==q)return hit(4,"literal_title_alternative")
            return null
        }
        if(sameWork(title,q)||sameWork(work,q))return hit(0,"exact_title")
        // A confirmed official edition with a parenthetical version label
        // remains relevant to even a short literal work title. Preserve its
        // own identity; do not strip that qualifier for deduplication.
        val baseTitle=ariaSearchFold(x.title.replace(Regex("\\s*\\([^()]{1,80}\\)\\s*$"),""))
        if(x.official&&baseTitle==q&&baseTitle!=title&&
            ariaCatalogConfidence(x.canonicalIdentity,x.catalogClaims)!=AriaCatalogConfidence.UNVERIFIED)
            return hit(1,"verified_official_version")
        if(credit==q&&x.type in setOf(AriaSearchType.TRACK,AriaSearchType.ALBUM))return hit(2,"exact_credit_query")
        if(tokenPrefix(title,q)||phrase(title,q)&&q.length>=5)return hit(3,"title_phrase")
        if(!exactLexical&&oneEdit(title,q))return hit(6,"bounded_typo")
        return null
    }
    val order=rows.mapNotNull(::rank).sortedWith(compareBy<AriaSearchRanked>{it.band}
        .thenByDescending{it.item.precisionAnchor}.thenBy{it.item.sourceRank})
        .distinctBy{identity(it.item)}
    // A late source can strengthen evidence and remove a now disqualified
    // candidate; it cannot arbitrarily reshuffle the still-valid visible prefix.
    val byId=order.associateBy{identity(it.item)};val used=hashSetOf<String>()
    val stable=committedPrefix.mapNotNull{byId[it]}.filter{used.add(identity(it.item))}
    val result=stable+order.filter{used.add(identity(it.item))}
    val visible=result.mapTo(hashSetOf()){it.item.key}
    return AriaSearchDecision(result,candidates.map{it.key}.filter{it !in visible},anchor)
}
