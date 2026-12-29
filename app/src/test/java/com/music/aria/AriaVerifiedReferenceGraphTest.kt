package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.*
import org.junit.Assert.*
import org.junit.Test

class AriaVerifiedReferenceGraphTest{
    private fun artist(c:AriaReferenceCatalog,id:String)=DirectReferenceArtist(c,id,"Artist",
        listOf("First","Second").mapIndexed{n,name->
            DirectReferenceEdition(c,"$id-e$n",id,name,2024,true,setOf(id),
                (1..2).map{pos->DirectReferenceTrack("$id-t$n-$pos","Song $n $pos",180000L+pos, pos,setOf(id))})
        })
    private fun row(provider:ProviderKey,kind:CatalogSearchKind,id:String,title:String,artistId:String?=null)=
        CatalogSearchItem(CatalogNativeIdentity(provider,kind,id,"br"),title,
            if(kind==CatalogSearchKind.ARTIST)null else "Artist",artistNativeId=artistId)
    @Test fun threeSourcesCollapseOnlyConfirmedArtistAndExactEditionOccurrences(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val y=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"y");val s=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val pairs=matchDirectReferenceArtists(listOf(a,y,s))
        val graph=buildVerifiedReferenceGraph(pairs)
        assertEquals(1,graph.groups.count{it.type==AriaSearchType.ARTIST})
        assertEquals(2,graph.groups.count{it.type==AriaSearchType.ALBUM})
        assertEquals(4,graph.groups.count{it.type==AriaSearchType.TRACK})
        assertTrue(graph.groups.all{it.keys.size==3&&ariaCatalogConfidence(it.identity,it.claims)==AriaCatalogConfidence.CONSENSUS})
        val rows=listOf(
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist"),
            row(BuiltInProviderKeys.YOUTUBE_MUSIC,CatalogSearchKind.ARTIST,"y","Artist"),
            row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.ARTIST,"s","Artist"),
            row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.ARTIST,"noise","Artist"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t0-1","Song 0 1","a"),
            row(BuiltInProviderKeys.YOUTUBE_MUSIC,CatalogSearchKind.TRACK,"y-t0-1","Song 0 1","y"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t0-2","Wrong title","a"),
            row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.TRACK,"s-t1-2","Song 1 2","noise"),
            row(BuiltInProviderKeys.MUSICBRAINZ,CatalogSearchKind.TRACK,"junk","Song 0 1"),
        )
        val ranked=verifiedReferenceSearchRows("Artist",rows,graph)
        assertEquals(2,ranked.size)
        assertEquals(AriaSearchType.ARTIST,ranked.first().proof.type)
        val reversed=verifiedReferenceSearchRows("Artist",rows.reversed(),graph)
        assertEquals(BuiltInProviderKeys.APPLE_MUSIC_WEB,reversed.first().row.identity.provider)
        assertEquals(AriaSearchType.TRACK,ranked.last().proof.type)
        assertEquals("Song 0 1",ranked.last().row.title)
    }
    @Test fun alternateArtworkOnlyUsesSameConfirmedGroupAndCurrentPermission(){
        val a=artist(AriaReferenceCatalog.AMS,"a")
        val s=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val ams=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        val spotify=row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.ARTIST,"s","Artist")
            .copy(artworkUrl="https://i.scdn.co/image/exact")
        val unrelated=spotify.copy(identity=spotify.identity.copy(nativeId="other"),artworkUrl="https://i.scdn.co/image/wrong")
        val rows=listOf(unrelated,spotify,ams)
        assertNull(verifiedReferenceSearchRows("Artist",rows,graph).single().row.artworkUrl)
        val result=verifiedReferenceSearchRows("Artist",rows,graph,allowAlternateArtwork={true}).single().row
        assertEquals(ams.identity,result.identity)
        assertEquals(spotify.artworkUrl,result.artworkUrl)
        assertEquals("https://is1-ssl.mzstatic.com/image/primary",verifiedReferenceSearchRows("Artist",
            listOf(spotify,ams.copy(artworkUrl="https://is1-ssl.mzstatic.com/image/primary")),graph,
            allowAlternateArtwork={true}).single().row.artworkUrl)
        assertNull(verifiedReferenceSearchRows("Artist",listOf(unrelated,ams),graph,allowAlternateArtwork={true}).single().row.artworkUrl)
    }
    @Test fun explicitOfficialSourceEditionExceptionNeverMeansAnySingleSourceHit(){
        val a=artist(AriaReferenceCatalog.AMS,"a")
        val y=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"y")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,y)))
        val artist=ReferenceNativeKey(AriaSearchType.ARTIST,AriaReferenceCatalog.AMS,"a")
        val title="OMG (Apple Music Version)"
        val edition=DirectReferenceEdition(AriaReferenceCatalog.AMS,"a-exclusive","a",
            title,2025,true,setOf("a"),listOf(DirectReferenceTrack("a-version",title,190000,1,setOf("a"))))
        val row=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-version",title,"a")
            .copy(albumNativeId="a-exclusive",durationMs=190000)
        val exception=officialSourceEditionEvidence(row,artist,edition)!!
        val allowed=appendVerifiedOfficialSourceEditions(graph,listOf(exception))
        val result=verifiedReferenceSearchRows("OMG",listOf(row),allowed).single()
        assertEquals(title,result.row.title)
        val artistRow=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        assertEquals(title,verifiedReferenceSearchRows("Artist OMG",listOf(artistRow,row),allowed).single().row.title)
        assertEquals(AriaCatalogConfidence.VERIFIED_SINGLE,ariaCatalogConfidence(result.proof.identity,result.proof.claims))
        assertTrue(verifiedReferenceSearchRows("OMG",listOf(row),
            appendVerifiedOfficialSourceEditions(AriaVerifiedReferenceGraph(emptyList()),listOf(exception))).isEmpty())
        assertNull(officialSourceEditionEvidence(row.copy(title="OMG"),artist,edition))
        assertNull(officialSourceEditionEvidence(row.copy(artistNativeId="other"),artist,edition))
        assertNull(officialSourceEditionEvidence(row.copy(albumNativeId="different"),artist,edition))
        assertNull(officialSourceEditionEvidence(row,artist,edition.copy(completeOfficialAudio=false)))
        assertNull(officialSourceEditionEvidence(row.copy(durationMs=210000),artist,edition))
    }
    @Test fun recordingCodeConfirmsAcrossDifferentOfficialEditionsOnlyAfterArtistProof(){
        val code="USABC2400001"
        fun target(a:DirectReferenceArtist,title:String,trackTitle:String="Target",native:String="extra",
            isrc:String=code):DirectReferenceArtist{
            val track=DirectReferenceTrack(a.nativeId+native,trackTitle,180000,1,setOf(a.nativeId),recordingIsrc=isrc)
            val ed=DirectReferenceEdition(a.catalog,a.nativeId+title,a.nativeId,title,2024,true,setOf(a.nativeId),listOf(track))
            return a.copy(editions=a.editions+ed)
        }
        val a=target(artist(AriaReferenceCatalog.AMS,"a"),"Original")
        val s=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),"Different edition")
        val key=ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"aextra")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        assertEquals(2,graph.find(key)?.claims?.count{it.proof==AriaIdentityProof.CONCORDANT_RECORDING_ISRC})
        val wrong=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),"Different edition","Target (Live)")
        assertNull(buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,wrong))).find(key))
        val ambiguous=target(s,"Another edition",native="second")
        assertNull(buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,ambiguous))).find(key))
        val weak=a.copy(editions=a.editions.takeLast(1))
        assertNull(buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(weak,s))).find(key))
    }
    @Test fun recordingPresentationDeduplicatesOnlyIndependentEqualCodesNotAlbumOccurrences(){
        val code="USABC2400001"
        fun source(c:AriaReferenceCatalog,id:String,different:Boolean=false,missing:Boolean=false):DirectReferenceArtist{
            val base=artist(c,id)
            return base.copy(editions=base.editions.mapIndexed{index,e->
                e.copy(tracks=e.tracks.mapIndexed{n,t->
                    if(n==0)t.copy(title="Repeated recording",durationMs=180000,
                        recordingIsrc=if(missing)null else if(different&&index==1)"USABC2400002" else code)
                    else t
                })
            })
        }
        val a=source(AriaReferenceCatalog.AMS,"a")
        val s=source(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val rows=listOf(row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.TRACK,"s-t1-1","Repeated recording","s"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t0-1","Repeated recording","a"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t1-1","Repeated recording","a"))
        assertEquals(2,graph.groups.count{it.type==AriaSearchType.TRACK&&it.recordingCode==code})
        val visible=verifiedReferenceSearchRows("Repeated recording",rows,graph)
        assertEquals(1,visible.size)
        assertEquals(BuiltInProviderKeys.APPLE_MUSIC_WEB,visible.single().row.identity.provider)
        assertEquals(2,graph.groups.count{it.type==AriaSearchType.ALBUM})
        val unprovenCode=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,source(AriaReferenceCatalog.SPOTIFY,"s",missing=true))))
        assertEquals(2,verifiedReferenceSearchRows("Repeated recording",rows,unprovenCode).size)
        val separate=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(
            source(AriaReferenceCatalog.AMS,"a",different=true),source(AriaReferenceCatalog.SPOTIFY,"s",different=true))))
        assertEquals(2,verifiedReferenceSearchRows("Repeated recording",rows,separate).size)
    }
    @Test fun typedArtistWorksRequireActualConfirmedCreditButRetainLiteralWorkTitle(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val s=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val artist=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        val owned=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ALBUM,"a-e0","First","a")
        // Text credit alone is neither necessary nor sufficient in a typed
        // artist query; current exact artist membership is authoritative.
        assertTrue(owned.copy(subtitle="Display alias") in verifiedReferenceSearchRows("Artist",
            listOf(artist,owned.copy(subtitle="Display alias")),graph,topResults=false).map{it.row})
        assertFalse(owned.copy(artistNativeId="different") in verifiedReferenceSearchRows("Artist",
            listOf(artist,owned.copy(artistNativeId="different")),graph,topResults=false).map{it.row})
    }
    @Test fun distinctOfficialCodeContextsCanProveArtistDespiteDifferentEditionLayouts(){
        fun source(c:AriaReferenceCatalog,id:String,title:String,editionNames:List<String>):DirectReferenceArtist{
            val editions=editionNames.mapIndexed{n,name->
                val tracks=(if(n==0)listOf(1,2)else listOf(3)).mapIndexed{pos,num->
                    DirectReferenceTrack(id+num,"Work $num",180000,pos+1,setOf(id),recordingIsrc="USABC240000"+num)
                }
                DirectReferenceEdition(c,id+"e"+n,id,name,2024,true,setOf(id),tracks)
            }
            return DirectReferenceArtist(c,id,title,editions)
        }
        val a=source(AriaReferenceCatalog.AMS,"a","The Artist",listOf("Original one","Original two"))
        val s=source(AriaReferenceCatalog.SPOTIFY,"s","Artist",listOf("Different one","Different two"))
        val pair=matchDirectReferenceArtists(listOf(a,s)).single()
        assertTrue(pair.editions.isEmpty())
        assertEquals(3,pair.codeRecordings.size)
        assertEquals(1,buildVerifiedReferenceGraph(listOf(pair)).groups.count{it.type==AriaSearchType.ARTIST})
        assertTrue(matchDirectReferenceArtists(listOf(a,s.copy(editions=s.editions.take(1)))).isEmpty())
        val bad=s.copy(editions=s.editions.map{ed->ed.copy(tracks=ed.tracks.map{it.copy(recordingIsrc=null)})})
        assertTrue(matchDirectReferenceArtists(listOf(a,bad)).isEmpty())
    }
    @Test fun onlyNewExactArtistPageEditionsAreTargeted(){
        val artist=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        val new=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"t","Track","a").copy(albumNativeId="new")
        val wrong=new.copy(identity=new.identity.copy(nativeId="bad"),artistNativeId="other",albumNativeId="wrong")
        val old=new.copy(identity=new.identity.copy(nativeId="old"),albumNativeId="old")
        assertEquals(setOf(AriaReferenceCatalog.AMS to "new"),referencePageEditionCandidates(listOf(artist,old),listOf(new,wrong),"Artist"))
        assertTrue(referencePageEditionCandidates(listOf(artist,old),listOf(new),"Different").isEmpty())
    }
    @Test fun literalUnconfirmedArtistDoesNotPromoteVerifiedTributeAndExactDetailCanRepairRow(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val s=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val bad=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Incorrect")
        val good=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        val exact=good.copy(artworkUrl="https://is1-ssl.mzstatic.com/image/exact")
        val expected=exact.copy(artworkSources=listOf(
            SearchArtworkSource(BuiltInProviderKeys.APPLE_MUSIC_WEB,checkNotNull(exact.artworkUrl))))
        for(candidates in listOf(listOf(bad,good,exact),listOf(exact,good,bad,exact))){
            assertEquals(expected,verifiedReferenceSearchRows("Artist",candidates,graph).single().row)
        }
        val tributeA=a.copy(title="Artist Tribute")
        val tributeS=s.copy(title="Artist Tribute")
        val tribute=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(tributeA,tributeS)))
        val fake=good.copy(identity=good.identity.copy(nativeId="literal-a"))
        val fake2=row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.ARTIST,"literal-s","Artist")
        assertTrue(verifiedReferenceSearchRows("Artist",listOf(fake,fake2,good.copy(title="Artist Tribute")),tribute).isEmpty())
    }
    @Test fun confirmedCompoundArtistAndActualTitlePrefixOnly(){
        val a=artist(AriaReferenceCatalog.AMS,"a");val s=artist(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val rows=listOf(row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t0-1","Song 0 1","a"),
            row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.TRACK,"a-t1-2","Song 1 2","a"))
        assertEquals(listOf("Song 0 1"),verifiedReferenceSearchRows("Artist Song 0",rows,graph).map{it.row.title})
        assertEquals(listOf("Song 0 1"),verifiedReferenceSearchRows("Song 0 Artist",rows,graph).map{it.row.title})
        assertTrue(verifiedReferenceSearchRows("Artist unknown",rows,graph).isEmpty())
    }
    @Test fun confirmedAlbumEditorialPrefixCanMatchCompoundWithoutGrantingIdentity(){
        fun source(c:AriaReferenceCatalog,id:String):DirectReferenceArtist{
            val base=artist(c,id)
            return base.copy(editions=base.editions.mapIndexed{index,e->
                if(index==0)e.copy(title="Artist 2nd EP Get Up") else e
            })
        }
        val a=source(AriaReferenceCatalog.AMS,"a");val s=source(AriaReferenceCatalog.SPOTIFY,"s")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,s)))
        val artist=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")
        val album=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ALBUM,"a-e0","Artist 2nd EP Get Up","a")
        val unrelated=album.copy(identity=album.identity.copy(nativeId="unknown"))
        val rows=listOf(artist,album,unrelated)
        assertEquals(listOf(album),verifiedReferenceSearchRows("Artist Get Up",rows,graph).map{it.row})
        assertEquals(listOf(album),verifiedReferenceSearchRows("Get Up Artist",rows,graph).map{it.row})
        assertTrue(verifiedReferenceSearchRows("Artist Get",rows,AriaVerifiedReferenceGraph(emptyList())).isEmpty())
        assertTrue(referenceSearchKey(album)!!.let{it.catalog to it.id} in preferredReferenceEditions(rows,"Artist Get Up"))
    }
    @Test fun differentDiscographyLayoutsCanCorroborateArtistOnly(){
        fun source(c:AriaReferenceCatalog,id:String,year:Int,qualifier:String)=DirectReferenceArtist(c,id,"Artist",
            listOf("Blue","Red").mapIndexed{n,name->
                DirectReferenceEdition(c,id+n,id,"$name ($qualifier)",year,true,setOf(id),
                    (1..4).map{pos->DirectReferenceTrack(id+n+"-"+pos,"Work $n $pos",180000+pos.toLong(),pos,setOf(id))})
            })
        val a=source(AriaReferenceCatalog.AMS,"a",1969,"2019 Mix")
        val s=source(AriaReferenceCatalog.SPOTIFY,"s",2009,"Remastered 2009")
        val proof=matchDirectReferenceArtists(listOf(a,s)).single()
        assertEquals(2,proof.artistContexts.size)
        assertTrue(proof.editions.isEmpty()&&proof.codeRecordings.isEmpty()&&proof.partialAnchors.isEmpty())
        assertEquals(listOf(AriaSearchType.ARTIST),buildVerifiedReferenceGraph(listOf(proof)).groups.map{it.type})
        assertTrue(matchDirectReferenceArtists(listOf(a,s.copy(editions=s.editions.take(1)))).isEmpty())
        val wrong=s.copy(editions=s.editions.map{e->e.copy(tracks=e.tracks.map{it.copy(durationMs=it.durationMs+5000)})})
        assertTrue(matchDirectReferenceArtists(listOf(a,wrong)).isEmpty())
    }
    @Test fun completeDiscrepantEditionCanConfirmMatchingTracksOnly(){
        fun target(a:DirectReferenceArtist,year:Int,wrong:Boolean,albumTitle:String="Target release"):DirectReferenceArtist{
            val tracks=(1..8).map{p->DirectReferenceTrack(a.nativeId+"target"+p,
                if(wrong&&p==8)"Other version"else "Target $p",180000L+p,p,setOf(a.nativeId))}
            return a.copy(editions=a.editions+DirectReferenceEdition(a.catalog,a.nativeId+"target",a.nativeId,
                albumTitle,year,true,setOf(a.nativeId),tracks))
        }
        val a=target(artist(AriaReferenceCatalog.AMS,"a"),1971,false)
        val s=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),1982,true)
        val pair=matchDirectReferenceArtists(listOf(a,s)).single()
        assertEquals(7,pair.layoutOccurrences.single().tracks.size)
        val graph=buildVerifiedReferenceGraph(listOf(pair))
        assertNotNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"atarget1")))
        assertNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"atarget8")))
        assertNull(graph.find(ReferenceNativeKey(AriaSearchType.ALBUM,AriaReferenceCatalog.AMS,"atarget")))
        val live=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),1982,false,"Target release (Live)")
        assertTrue(matchDirectReferenceArtists(listOf(a,live)).single().layoutOccurrences.isEmpty())
    }
    @Test fun completeLayoutContextDoesNotGrantUncreditedOtherSlots(){
        fun target(a:DirectReferenceArtist,year:Int,credited:Set<Int>)=a.copy(editions=a.editions+DirectReferenceEdition(
            a.catalog,a.nativeId+"mix",a.nativeId,"Target mix edition",year,true,setOf(a.nativeId),
            (1..8).map{p->DirectReferenceTrack(a.nativeId+"mix"+p,"Track $p",180000L+p,p,
                if(p in credited)setOf(a.nativeId)else emptySet())}))
        val a=target(artist(AriaReferenceCatalog.AMS,"a"),1971,setOf(2,3))
        val s=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),1982,setOf(2,4))
        val pair=matchDirectReferenceArtists(listOf(a,s)).single()
        assertEquals(listOf("amix2"),pair.layoutOccurrences.single().tracks.map{it.left.nativeId})
        val graph=buildVerifiedReferenceGraph(listOf(pair))
        assertNotNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"amix2")))
        assertNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"amix3")))
        val album=graph.find(ReferenceNativeKey(AriaSearchType.ALBUM,AriaReferenceCatalog.AMS,"amix"))!!
        assertTrue(album.claims.all{it.proof==AriaIdentityProof.CONCORDANT_OFFICIAL_ALBUM_AUDIO})
    }
    @Test fun identicalCompleteAlbumAudioPermitsDateConflictWithAmsRepresentative(){
        fun target(a:DirectReferenceArtist,year:Int,wrong:Boolean=false)=a.copy(editions=a.editions+DirectReferenceEdition(
            a.catalog,a.nativeId+"album",a.nativeId,"Exact album",year,true,setOf(a.nativeId),
            (1..8).map{p->DirectReferenceTrack(a.nativeId+"album"+p,if(wrong&&p==8)"Other version"else "Track $p",
                180000L+p,p,if(p==1)setOf(a.nativeId)else emptySet())}))
        val a=target(artist(AriaReferenceCatalog.AMS,"a"),1971)
        val s=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),1982)
        val pair=matchDirectReferenceArtists(listOf(a,s)).single()
        assertEquals(1,pair.audioAlbumPairs.size)
        val graph=buildVerifiedReferenceGraph(listOf(pair))
        val album=graph.find(ReferenceNativeKey(AriaSearchType.ALBUM,AriaReferenceCatalog.AMS,"aalbum"))!!
        assertTrue(album.claims.all{it.proof==AriaIdentityProof.CONCORDANT_OFFICIAL_ALBUM_AUDIO})
        val ams=row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ALBUM,"aalbum","Exact album","a").copy(releaseDate="1971")
        val spotify=row(BuiltInProviderKeys.SPOTIFY,CatalogSearchKind.ALBUM,"salbum","Exact album","s").copy(releaseDate="1982")
        assertEquals("1971",verifiedReferenceSearchRows("Exact album",listOf(spotify,ams),graph).single().row.releaseDate)
        assertNotNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"aalbum1")))
        assertNull(graph.find(ReferenceNativeKey(AriaSearchType.TRACK,AriaReferenceCatalog.AMS,"aalbum2")))
        val differing=target(artist(AriaReferenceCatalog.SPOTIFY,"s"),1982,true)
        assertTrue(matchDirectReferenceArtists(listOf(a,differing)).single().audioAlbumPairs.isEmpty())
    }
    @Test fun noSingleSourceOrConflictingHomonymsAreAdmitted(){
        val a=artist(AriaReferenceCatalog.AMS,"a")
        val y=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"y")
        val other=artist(AriaReferenceCatalog.YOUTUBE_MUSIC,"z")
        val graph=buildVerifiedReferenceGraph(matchDirectReferenceArtists(listOf(a,y,other)))
        assertTrue(graph.groups.isEmpty())
        assertTrue(verifiedReferenceSearchRows("Artist",listOf(row(BuiltInProviderKeys.APPLE_MUSIC_WEB,CatalogSearchKind.ARTIST,"a","Artist")),graph).isEmpty())
    }
}
