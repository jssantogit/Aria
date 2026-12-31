package com.music.aria.data.catalog.metadata

import com.music.aria.ui.*
import kotlin.math.abs

/** Current provider-owned metadata, not an inferred MusicBrainz title match.
 * An edition is eligible only after exact native artist membership and a
 * complete official audio-only tracklist have been verified by its adapter. */
@kotlinx.serialization.Serializable
internal data class DirectReferenceTrack(
    val nativeId:String,val title:String,val durationMs:Long,val position:Int,
    val artistNativeIds:Set<String>,val contextualCredit:Boolean=false,val explicitAudio:Boolean=true,
    val recordingIsrc:String?=null,
)
@kotlinx.serialization.Serializable
internal data class DirectReferenceEdition(
    val catalog:AriaReferenceCatalog,val nativeId:String,val artistNativeId:String,
    val title:String,val year:Int?,val completeOfficialAudio:Boolean,
    val creditedArtistIds:Set<String>,val tracks:List<DirectReferenceTrack>,
    val officialArtistAlbumContext:Boolean=completeOfficialAudio,
)
@kotlinx.serialization.Serializable
internal data class DirectReferenceArtist(
    val catalog:AriaReferenceCatalog,val nativeId:String,val title:String,
    val editions:List<DirectReferenceEdition>,
)
internal data class DirectReferenceEditionPair(
    val left:DirectReferenceEdition,val right:DirectReferenceEdition,
)
internal data class DirectReferenceTrackPair(val left:DirectReferenceTrack,val right:DirectReferenceTrack)
internal data class DirectReferencePartialEditionPair(
    val left:DirectReferenceEdition,val right:DirectReferenceEdition,val tracks:List<DirectReferenceTrackPair>,
)
internal data class DirectReferenceArtistContext(val left:DirectReferenceEdition,val right:DirectReferenceEdition,val titles:Set<String>)
internal data class DirectReferenceArtistPair(
    val left:DirectReferenceArtist,val right:DirectReferenceArtist,
    val editions:List<DirectReferenceEditionPair>,val partialAnchors:List<DirectReferencePartialEditionPair> = emptyList(),
    val codeRecordings:List<DirectReferenceTrackPair> = emptyList(),
    val artistContexts:List<DirectReferenceArtistContext> = emptyList(),
    val layoutOccurrences:List<DirectReferencePartialEditionPair> = emptyList(),
    val audioAlbumPairs:List<DirectReferenceEditionPair> = emptyList(),
){
    val identity:String get()="direct-artist:${left.catalog.name}:${left.nativeId}|${right.catalog.name}:${right.nativeId}"
    val claims:List<AriaReferenceClaim> get()=listOf(left,right).map{
        AriaReferenceClaim(it.catalog,it.nativeId,identity,AriaIdentityProof.CONCORDANT_OFFICIAL_DISCOGRAPHY)
    }
}
/** Format-only suffixes are not version names. Never remove live, remix,
 * remaster, acoustic or exclusive edition qualifiers. */
/** Candidate label normalization only. The actual artist identity still
 * requires independent official recordings; spacing or 'The' alone never
 * creates a match or merges namesakes. */
internal fun directReferenceArtistTitle(s:String)=ariaSearchFold(s).removePrefix("the ").replace(" ","")
internal fun directReferenceEditionTitle(s:String)=ariaSearchFold(s.replace(
    Regex("""(?i)\s+-\s+(single|ep)$"""),""))
/** Exact physical ordinal for a complete official album. A multidisc
 * release requires explicit, contiguous disc and track positions. Partial
 * multidisc pages cannot infer global ordinals from track numbers. */
internal fun referencePhysicalPositions(positions:List<Pair<Int?,Int?>>,complete:Boolean):List<Int>?{
    if(!complete||positions.isEmpty()||positions.size>100)return null
    val multi=positions.any{(disc,_) -> (disc?:1)>1}
    if(multi&&positions.any{(disc,track)->disc==null||track==null})return null
    val actual=positions.mapIndexed{i,(disc,track)->(disc?:1) to (track?:i+1)}
    if(actual.first()!=(1 to 1))return null
    for((a,b) in actual.zipWithNext()){
        if(!((b.first==a.first&&b.second==a.second+1)||(b.first==a.first+1&&b.second==1)))return null
    }
    return positions.indices.map{it+1}
}
/** Candidate album-work context only. Release qualifiers are deliberately
 * preserved by directReferenceEditionTitle and in the recording graph. */
internal fun referenceArtistAlbumContextTitle(title:String):String{
    var value=title
    val qualifier=Regex("""(?i)\s*[\[(]([^()\[\]]{1,100})[\])]\s*$""")
    repeat(2){
        val m=qualifier.find(value)?:return@repeat
        val suffix=ariaSearchFold(m.groupValues[1])
        if(suffix.split(' ').any{it in setOf("remastered","remaster","mix","deluxe","edition","version","album","anniversary","expanded","bonus","reissue","mono","stereo","set")})
            value=value.substring(0,m.range.first)
    }
    return directReferenceEditionTitle(value)
}
private fun acceptedEdition(e:DirectReferenceEdition,a:DirectReferenceArtist):Boolean{
    if(e.catalog!=a.catalog||e.artistNativeId!=a.nativeId||e.nativeId.isBlank()||
        !e.completeOfficialAudio||e.year==null||e.year !in 1900..2100||directReferenceEditionTitle(e.title).isBlank()||
        a.nativeId !in e.creditedArtistIds||e.tracks.isEmpty()||e.tracks.size>100)return false
    return e.tracks.map{it.position}==(1..e.tracks.size).toList()&&
        e.tracks.map{it.nativeId}.distinct().size==e.tracks.size&&
        e.tracks.all{it.nativeId.isNotBlank()&&ariaSearchFold(it.title).isNotBlank()&&
            it.durationMs in 15_000L..7_200_000L&&a.nativeId in it.artistNativeIds&&it.explicitAudio}
}
internal fun directReferenceIsrc(raw:String?):String?=raw?.trim()?.uppercase()?.takeIf{it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}"))}
private fun codesCompatible(a:DirectReferenceTrack,b:DirectReferenceTrack):Boolean{
    val x=directReferenceIsrc(a.recordingIsrc);val y=directReferenceIsrc(b.recordingIsrc)
    return x==null||y==null||x==y
}
private fun editionMatches(a:DirectReferenceEdition,b:DirectReferenceEdition):Boolean=
    a.catalog!=b.catalog&&a.year==b.year&&directReferenceEditionTitle(a.title)==directReferenceEditionTitle(b.title)&&
        a.tracks.size==b.tracks.size&&a.tracks.zip(b.tracks).all{(x,y)->
            x.position==y.position&&ariaSearchFold(x.title)==ariaSearchFold(y.title)&&abs(x.durationMs-y.durationMs)<=2_000L&&codesCompatible(x,y)&&(!x.contextualCredit||!y.contextualCredit)
        }
/** A source may omit videos from a catalog page. Such a page is not a
 * complete edition, but its explicitly audio-only occurrences can be
 * affirmative artist evidence. The other catalog must substantiate the
 * recording at the same edition position, with an explicit artist credit
 * on at least one side. Missing slots are never synthesized. */
private fun partialContext(e:DirectReferenceEdition,a:DirectReferenceArtist):Boolean=
    e.catalog==a.catalog&&e.artistNativeId==a.nativeId&&e.nativeId.isNotBlank()&&
        e.officialArtistAlbumContext&&e.year!=null&&e.year in 1900..2100&&
        directReferenceEditionTitle(e.title).isNotBlank()&&a.nativeId in e.creditedArtistIds&&
        e.tracks.isNotEmpty()&&e.tracks.size<=100&&e.tracks.map{it.position}.distinct().size==e.tracks.size

private fun matchPositiveAudio(a:DirectReferenceEdition,b:DirectReferenceEdition):List<DirectReferenceTrackPair>{
    if(a.catalog==b.catalog||a.year!=b.year||directReferenceEditionTitle(a.title)!=directReferenceEditionTitle(b.title))return emptyList()
    if(a.completeOfficialAudio&&b.completeOfficialAudio)return emptyList() // no repair of conflicting complete editions
    fun valid(t:DirectReferenceTrack,id:String)=t.explicitAudio&&t.nativeId.isNotBlank()&&t.position in 1..100&&
        t.durationMs in 15_000L..7_200_000L&&ariaSearchFold(t.title).isNotBlank()&&id in t.artistNativeIds
    val left=a.tracks.filter{valid(it,a.artistNativeId)}
    val right=b.tracks.filter{valid(it,b.artistNativeId)}
    val byPosition=right.associateBy{it.position}
    val matches=mutableListOf<DirectReferenceTrackPair>()
    for(x in left){
        val y=byPosition[x.position]?:continue
        // Overlapping affirmative slots must agree; never use only the
        // convenient matching subset of a contradictory edition.
        if(ariaSearchFold(x.title)!=ariaSearchFold(y.title)||abs(x.durationMs-y.durationMs)>2_000L||!codesCompatible(x,y))return emptyList()
        if(x.contextualCredit&&y.contextualCredit)continue
        if(left.count{it.nativeId==x.nativeId}!=1||right.count{it.nativeId==y.nativeId}!=1)continue
        matches+=DirectReferenceTrackPair(x,y)
    }
    return matches
}

/** A recording can belong to different official editions. After the
 * artist itself is proven, explicit matching codes, title/version, audio,
 * credit and duration can establish the recording without album equality.
 * Do not choose between competing native IDs or conflicting versions. */
private fun matchCodeRecordings(a:DirectReferenceArtist,b:DirectReferenceArtist):List<DirectReferenceTrackPair>{
    fun candidates(artist:DirectReferenceArtist):Map<String,DirectReferenceTrack>{
        return artist.editions.filter{partialContext(it,artist)}.flatMap{it.tracks}
            .filter{it.explicitAudio&&it.nativeId.isNotBlank()&&artist.nativeId in it.artistNativeIds&&
                it.position in 1..100&&it.durationMs in 15_000L..7_200_000L&&ariaSearchFold(it.title).isNotBlank()&&directReferenceIsrc(it.recordingIsrc)!=null}
            .groupBy{directReferenceIsrc(it.recordingIsrc)!!}.mapNotNull{(code,rows)->
                val ids=rows.map{it.nativeId}.distinct()
                val titles=rows.map{ariaSearchFold(it.title)}.distinct()
                if(ids.size!=1||titles.size!=1||rows.maxOf{it.durationMs}-rows.minOf{it.durationMs}>2_000L)null
                else code to rows.firstOrNull{!it.contextualCredit}.let{it?:rows.first()}
            }.toMap()
    }
    val left=candidates(a);val right=candidates(b)
    return left.mapNotNull{(code,x)->right[code]?.takeIf{y->
        ariaSearchFold(x.title)==ariaSearchFold(y.title)&&abs(x.durationMs-y.durationMs)<=2_000L&&
            (!x.contextualCredit||!y.contextualCredit)
    }?.let{DirectReferenceTrackPair(x,it)}}
}

/** Artist agreement across different official album layouts is possible
 * with three independent exact recording codes and real distinct album
 * contexts on BOTH sides. Reissued copies of the same code set are not
 * two contexts. Never rely on title, artist name or MBID alone. */
private fun codeArtistProof(a:DirectReferenceArtist,b:DirectReferenceArtist,tracks:List<DirectReferenceTrackPair>):Boolean{
    val codes=tracks.mapNotNull{directReferenceIsrc(it.left.recordingIsrc)}.toSet()
    if(codes.size<3)return false
    fun distinctContexts(artist:DirectReferenceArtist):Boolean{
        val contexts=artist.editions.filter{partialContext(it,artist)}.map{edition->
            directReferenceEditionTitle(edition.title) to edition.tracks.filter{t->
                t.explicitAudio&&artist.nativeId in t.artistNativeIds&&t.position in 1..100
            }.mapNotNull{directReferenceIsrc(it.recordingIsrc)}.filter{it in codes}.toSet()
        }.filter{it.second.isNotEmpty()}
        return contexts.indices.any{i->contexts.drop(i+1).any{other->
            contexts[i].first!=other.first&&
                (contexts[i].second-other.second).isNotEmpty()&&(other.second-contexts[i].second).isNotEmpty()
        }}
    }
    return distinctContexts(a)&&distinctContexts(b)
}
/** Independent official artist discography corroboration even if catalogs
 * disagree about edition labels/dates. This proves ONLY the artist, never
 * an album or a recording equivalence. Require two different album-work
 * contexts, >=3 exact credited recordings per context, high overlap, and
 * distinct musical evidence across contexts. */
private fun matchArtistContexts(a:DirectReferenceArtist,b:DirectReferenceArtist):List<DirectReferenceArtistContext>{
    fun tracks(e:DirectReferenceEdition,id:String)=e.tracks.filter{t->
        t.explicitAudio&&id in t.artistNativeIds&&t.nativeId.isNotBlank()&&
            t.durationMs in 15_000L..7_200_000L&&ariaSearchFold(t.title).isNotBlank()
    }.groupBy{ariaSearchFold(it.title)}.mapNotNull{(name,rows)->rows.singleOrNull()?.let{name to it}}.toMap()
    val candidates=a.editions.filter{partialContext(it,a)}.flatMap{x->
        b.editions.filter{partialContext(it,b)&&referenceArtistAlbumContextTitle(x.title).isNotBlank()&&
            referenceArtistAlbumContextTitle(x.title)==referenceArtistAlbumContextTitle(it.title)}.mapNotNull{y->
            val left=tracks(x,a.nativeId);val right=tracks(y,b.nativeId)
            val matched=left.keys.intersect(right.keys).filter{name->
                val l=left.getValue(name);val r=right.getValue(name)
                abs(l.durationMs-r.durationMs)<=2_000L&&codesCompatible(l,r)&&(!l.contextualCredit||!r.contextualCredit)
            }.toSet()
            if(matched.size>=3&&matched.size*4>=minOf(left.size,right.size)*3)
                DirectReferenceArtistContext(x,y,matched)else null
        }
    }.groupBy{referenceArtistAlbumContextTitle(it.left.title)}.values.map{it.maxBy{c->c.titles.size}}
    if(candidates.flatMap{it.titles}.distinct().size<6)return emptyList()
    val independent=candidates.indices.any{i->candidates.drop(i+1).any{other->
        (candidates[i].titles-other.titles).size>=2&&(other.titles-candidates[i].titles).size>=2
    }}
    return if(independent)candidates else emptyList()
}
/** After the artist has independent proof, a fully observed official
 * album may have date/layout discrepancies. Confirm only matching audio
 * at the SAME exact edition title and physical position with credit,
 * duration and version intact. Strong contextual overlap is required;
 * the discrepant edition itself is not merged, nor any conflicting slot.
 * For different years require equal complete size and >=6 matches.
 */
private fun matchCompleteLayoutOccurrences(a:DirectReferenceArtist,b:DirectReferenceArtist,
    exact:List<DirectReferenceEditionPair>):List<DirectReferencePartialEditionPair>{
    // A missing or collaborative credit on a different slot cannot
    // establish that recording's identity, but it need not erase actual
    // corroborated title/duration/position evidence for the album layout.
    // The exact artist-album context and COMPLETE audio ordinal remain
    // mandatory. Only positively credited matching slots are admitted.
    fun layout(e:DirectReferenceEdition,artist:DirectReferenceArtist)=partialContext(e,artist)&&e.completeOfficialAudio&&
        e.tracks.map{it.position}==(1..e.tracks.size).toList()&&e.tracks.map{it.nativeId}.distinct().size==e.tracks.size&&
        e.tracks.all{it.explicitAudio&&it.nativeId.isNotBlank()&&it.durationMs in 15_000L..7_200_000L&&ariaSearchFold(it.title).isNotBlank()}
    val candidates=a.editions.filter{layout(it,a)}.flatMap{x->
        b.editions.filter{y->layout(y,b)&&directReferenceEditionTitle(x.title)==directReferenceEditionTitle(y.title)&&
            exact.none{it.left.nativeId==x.nativeId||it.right.nativeId==y.nativeId}}.mapNotNull{y->
            val aligned=x.tracks.zip(y.tracks).mapNotNull{(l,r)->
                if(l.position==r.position&&ariaSearchFold(l.title)==ariaSearchFold(r.title)&&
                    abs(l.durationMs-r.durationMs)<=2_000L&&codesCompatible(l,r))
                    DirectReferenceTrackPair(l,r)else null
            }
            val pairs=aligned.filter{(l,r)->a.nativeId in l.artistNativeIds&&b.nativeId in r.artistNativeIds&&
                (!l.contextualCredit||!r.contextualCredit)}
            if(pairs.isEmpty()||aligned.size<3||aligned.size*5<maxOf(x.tracks.size,y.tracks.size)*4||
                x.year!=y.year&&(x.tracks.size!=y.tracks.size||aligned.size<6))null
            else DirectReferencePartialEditionPair(x,y,pairs)
        }
    }
    return candidates.filter{e->candidates.count{it.left.nativeId==e.left.nativeId}==1&&
        candidates.count{it.right.nativeId==e.right.nativeId}==1}
}
internal fun matchDirectReferenceArtists(artists:List<DirectReferenceArtist>):List<DirectReferenceArtistPair>{
    val candidates=artists.distinct().groupBy{it.catalog to it.nativeId}.values.mapNotNull{it.singleOrNull()}.sortedWith(compareBy({it.catalog.ordinal},{it.nativeId}))
    val matches=mutableListOf<DirectReferenceArtistPair>()
    for((index,a) in candidates.withIndex())for(b in candidates.drop(index+1)){
        if(a.catalog==b.catalog||a.nativeId.isBlank()||b.nativeId.isBlank()||
            directReferenceArtistTitle(a.title).isBlank()||directReferenceArtistTitle(a.title)!=directReferenceArtistTitle(b.title))continue
        val left=a.editions.filter{acceptedEdition(it,a)}
        val right=b.editions.filter{acceptedEdition(it,b)}
        val edges=left.flatMap{x->right.filter{editionMatches(x,it)}.map{DirectReferenceEditionPair(x,it)}}
        // An edition with multiple possible counterparts remains ambiguous.
        val exact=edges.filter{e->edges.count{it.left.nativeId==e.left.nativeId}==1&&
            edges.count{it.right.nativeId==e.right.nativeId}==1}
            .distinctBy{directReferenceEditionTitle(it.left.title)}
        val partialEdges=a.editions.filter{partialContext(it,a)}.flatMap{x->
            b.editions.filter{partialContext(it,b)}.mapNotNull{y->
                matchPositiveAudio(x,y).takeIf{it.isNotEmpty()}?.let{DirectReferencePartialEditionPair(x,y,it)}
            }
        }
        // Any ambiguous edition counterpart remains unproven, including
        // a partial candidate competing against an already complete match.
        val partial=partialEdges.filter{e->
            partialEdges.count{it.left.nativeId==e.left.nativeId}==1&&partialEdges.count{it.right.nativeId==e.right.nativeId}==1&&
                exact.none{it.left.nativeId==e.left.nativeId||it.right.nativeId==e.right.nativeId||
                    directReferenceEditionTitle(it.left.title)==directReferenceEditionTitle(e.left.title)}
        }.distinctBy{directReferenceEditionTitle(it.left.title)}
        val songs=(exact.flatMap{it.left.tracks}.map{ariaSearchFold(it.title)}+
            partial.flatMap{it.tracks}.map{ariaSearchFold(it.left.title)}).distinct()
        // Two distinct official album contexts and >2 independently
        // concordant audio recordings corroborate artist identity. Only
        // full exact editions can be advertised as complete albums.
        val codes=matchCodeRecordings(a,b)
        val standard=exact.size+partial.size>=2&&songs.size>=3||codeArtistProof(a,b,codes)
        val contexts=if(standard)emptyList()else matchArtistContexts(a,b)
        if(standard||contexts.isNotEmpty()){
            val layout=matchCompleteLayoutOccurrences(a,b,exact)
            // Same exact version label and IDENTICAL complete audio order
            // can identify the digital album collection even when dates
            // differ or some unrelated track credits are absent. This is
            // not a claim about physical UPC editions; never merge a
            // divergent slot, different version, or ambiguous counterpart.
            val audioAlbums=layout.filter{p->
                p.left.tracks.size==p.right.tracks.size&&
                    p.left.tracks.zip(p.right.tracks).all{(l,r)->
                        l.position==r.position&&ariaSearchFold(l.title)==ariaSearchFold(r.title)&&
                            abs(l.durationMs-r.durationMs)<=2_000L&&codesCompatible(l,r)
                    }
            }.map{DirectReferenceEditionPair(it.left,it.right)}
            matches+=DirectReferenceArtistPair(a,b,exact,partial,codes,contexts,layout,audioAlbums)
        }
    }
    // Do not pick arbitrary homonyms or merge several native profiles from
    // the same catalog. Independent third-catalog pairs may coexist.
    fun competitor(a:DirectReferenceArtist,b:DirectReferenceArtist)=matches.count{
        (it.left.catalog==a.catalog&&it.left.nativeId==a.nativeId&&it.right.catalog==b.catalog)||
        (it.right.catalog==a.catalog&&it.right.nativeId==a.nativeId&&it.left.catalog==b.catalog)
    }
    return matches.filter{competitor(it.left,it.right)==1&&competitor(it.right,it.left)==1}
}
