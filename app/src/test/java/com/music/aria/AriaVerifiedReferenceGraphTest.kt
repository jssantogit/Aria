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
        assertEquals(AriaSearchType.TRACK,ranked.last().proof.type)
        assertEquals("Song 0 1",ranked.last().row.title)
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
