package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.spotify.*
import com.music.aria.data.catalog.provider.spotify.Entry
import com.music.aria.data.catalog.provider.spotify.Key
import com.music.aria.data.catalog.provider.spotify.Section
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpotifyCompositionTest {
    private fun key(kind:Kind,n:Int) = Key(kind,n.toString().padStart(22,'a'))
    private fun entry(kind:Kind,n:Int,title:String="Item $n",credit:String?=null,duration:Long?=null) =
        Entry(key(kind,n),title,credit=credit,durationMs=duration)
    private val on = SpotifyOptions(true,emptySet())
    @Test fun nativeGestureAndBufferedPagingAdvanceOnlyOneWindow(){
        val gesture=SupplementalPagingGesture()
        assertFalse(gesture.admit(true,false,true))
        assertTrue(gesture.admit(true,true,true))
        assertFalse(gesture.admit(true,true,false))
        assertFalse(gesture.admit(true,true,true))
        assertFalse(gesture.admit(false,true,true))
        assertTrue(gesture.admit(true,true,true))
        assertEquals(SpotifyPageReveal(40,false),spotifyRevealNext(20,50,true))
        assertEquals(SpotifyPageReveal(60,true),spotifyRevealNext(40,50,true))
        assertEquals(SpotifyPageReveal(60,false),spotifyRevealNext(40,55,false))
        assertNull(spotifyRevealNext(60,55,false))
    }
    @Test fun masterAndAreaOffDoNotDispatch() = runBlocking {
        for (option in listOf(SpotifyOptions(false,emptySet()),SpotifyOptions(true,setOf("HOME")))) {
            assertTrue(spotifyRooms(option,CatalogArea.HOME,"","",0,false){error("source must stay untouched")}.isEmpty())
        }
    }
    @Test fun homeRetainsSourceOrderAndTrueTwentyItemWindow() = runBlocking {
        val queries = mutableListOf<Query>()
        val progressive = mutableListOf<Int>()
        val raw = (1..25).map { entry(Kind.TRACK,it).copy(position=it) }
        val rooms=spotifyRooms(on,CatalogArea.HOME,"","",0,false,publish={progressive+=it.size}) { q ->
            queries+=q
            Page(subject=Entry(requireNotNull(q.key),"Source"),groups=mapOf(Section.MEMBERS to raw),request=q)
        }
        assertEquals(2,queries.size)
        assertEquals(listOf(1,2),progressive)
        assertEquals(listOf("Top 50 global","Hits do momento"),rooms.map{it.title})
        for(room in rooms){
            assertEquals(raw.take(20),room.entries)
            assertEquals(25,room.sourcePage!!.groups.getValue(Section.MEMBERS).size)
            assertEquals(Section.MEMBERS,room.section)
            assertNotNull(room.more)
        }
        val noChart=SpotifyOptions(true,setOf("CHARTS"))
        val only=spotifyRooms(noChart,CatalogArea.HOME,"","",0,false){ q ->
            Page(subject=Entry(q.key!!,"Source"),groups=mapOf(Section.MEMBERS to raw),request=q)
        }
        assertEquals(listOf("Hits do momento"),only.map{it.title})
    }
    @Test fun exploreDoesNotInventUnavailablePlaylistAndNeverLoadsDisabledSources() = runBlocking {
        val queried=mutableListOf<Key>()
        val option=SpotifyOptions(true,setOf("EDITORIAL"))
        val result=spotifyRooms(option,CatalogArea.EXPLORE,"","",0,false){q->
            queried+=q.key!!
            if(queried.size==2) null else Page(subject=Entry(q.key!!,"Actual "+queried.size),request=q)
        }
        assertEquals(3,queried.size)
        assertEquals(2,result.single().entries.size)
        assertEquals(Section.PLAYLISTS,result.single().section)
        assertNull(result.single().more)
    }
    @Test fun searchIsTypedAndPodcastSwitchAppliesToEveryDestination() = runBlocking {
        val q=Query(Operation.SEARCH,"Test")
        val p=Page(groups=mapOf(Section.ARTISTS to listOf(entry(Kind.ARTIST,1)),
            Section.ALBUMS to listOf(entry(Kind.ALBUM,1)),
            Section.SHOWS to listOf(entry(Kind.SHOW,1))),next=q.copy(offset=20),request=q)
        val off=SpotifyOptions(true,setOf("PODCASTS"))
        val rooms=spotifyRooms(off,CatalogArea.SEARCH,"Test","ALL",0,true){p}
        assertEquals(listOf(Section.ARTISTS,Section.ALBUMS),rooms.map{it.section})
        assertTrue(rooms.all{it.sourcePage===p && it.more==q})
        assertFalse(off.allowsQuery(Query.forKey(key(Kind.SHOW,1))))
        assertFalse(off.allowsQuery(Query.forKey(key(Kind.EPISODE,1))))
        assertFalse(off.allowsQuery(Query(Operation.SHOW_EPISODES,key(Kind.SHOW,1).id)))
        assertTrue(on.allowsQuery(Query.forKey(key(Kind.SHOW,1))))
    }
    @Test fun artistNameCandidateCannotGrantArtistIdentityButExactRouteCan() = runBlocking {
        val artist=entry(Kind.ARTIST,1,"Same Name")
        val album=entry(Kind.ALBUM,1,"A")
        val requests=mutableListOf<Query>()
        suspend fun load(q:Query):Page? {
            requests+=q
            return when(q.op){
                Operation.SEARCH -> Page(groups=mapOf(Section.ARTISTS to listOf(artist)),request=q)
                Operation.ARTIST -> Page(subject=artist,groups=mapOf(Section.ALBUMS to listOf(album)),request=q)
                Operation.ARTIST_DISCOGRAPHY -> Page(groups=mapOf(Section.DISCOGRAPHY to listOf(album)),request=q,next=q.copy(offset=20))
                else -> null
            }
        }
        val candidate=spotifyRooms(on,CatalogArea.ARTIST,artist.title,"",0,true,"catalog:ARTIST:unlinked",load=::load)
        assertEquals(listOf(Operation.SEARCH),requests.map{it.op})
        assertTrue(candidate.single().title.startsWith("Correspondências"))
        requests.clear()
        val exact=spotifyRooms(on,CatalogArea.ARTIST,artist.title,"",0,true,artist.key.uri,load=::load)
        assertEquals(listOf(Operation.ARTIST,Operation.ARTIST_DISCOGRAPHY),requests.map{it.op})
        assertEquals(listOf(Section.ALBUMS,Section.DISCOGRAPHY),exact.map{it.section})
        assertEquals(Operation.ARTIST_DISCOGRAPHY,exact.last().sourcePage?.next?.op)
    }
    @Test fun exactTrackRequiresCreditDurationAndOneIdentityAndCapabilitiesAreIndependent() {
        val match=entry(Kind.TRACK,1,"T","A",180000)
        val other=entry(Kind.TRACK,2,"T","A",181000)
        assertEquals(match,spotifyExactTrack(listOf(match)," T ","A",179500))
        assertNull(spotifyExactTrack(listOf(match,other),"T","A",180000))
        assertNull(spotifyExactTrack(listOf(match),"T","B",180000))
        assertNull(spotifyExactTrack(listOf(match),"T","A",0))
        val options=SpotifyOptions(true,setOf("CREDITS","CONCERTS","PROFILE","ART","RELATIONS"))
        assertFalse(options.allowsQuery(Query(Operation.CREDITS,match.key.id)))
        assertFalse(options.allowsQuery(Query(Operation.SIMILAR_ALBUMS,match.key.id)))
        assertFalse(options.allowsQuery(Query(Operation.ARTIST_CONCERTS,key(Kind.ARTIST,1).id)))
        assertFalse(options.allowsKey(Key(Kind.USER,"validuser")))
        assertFalse(options.art)
        assertTrue(options.allowsQuery(Query.forKey(match.key)))
    }
}
