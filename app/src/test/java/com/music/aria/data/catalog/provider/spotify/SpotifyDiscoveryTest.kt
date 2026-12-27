package com.music.aria.data.catalog.provider.spotify

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SpotifyDiscoveryTest {
    private val id = "a".repeat(22)
    private val id2 = "b".repeat(22)
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun sample(op: Operation, body: String) = decode(Query(op,id),obj("""{"data":{"${op.root}":$body}}"""))
    private val track = """{"uri":"spotify:track:$id","name":"T","trackDuration":{"totalMilliseconds":123000}}"""
    private val album = """{"uri":"spotify:album:$id","name":"A","date":{"isoString":"2026-04","precision":"MONTH"}}"""
    private val artist = """{"uri":"spotify:artist:$id","profile":{"name":"B"},"stats":{"monthlyListeners":12345}}"""
    private fun playlist(rows: String, total: Int = 4, rev: String = "v1") =
        obj("""{"data":{"playlistV2":{"uri":"spotify:playlist:$id","name":"P","revisionId":"$rev","content":{"totalCount":$total,"items":[$rows]}}}}""")
    private val member = """{"itemV2":{"data":$track}}"""

    @Test fun positionsAreRawAndRepeatsAreIntentional() {
        val q = Query(Operation.PLAYLIST,id)
        val p = decode(q, playlist("$member,null,$member"))
        assertEquals(3,p.next?.offset)
        val next = p.next!!
        val final = p.append(next, decode(next,playlist(member)))
        assertEquals(listOf(1,3,4),final.groups.getValue(Section.MEMBERS).map { it.position })
        assertEquals(1,final.rejected)
        assertNull(final.next)
        assertThrows(Failure::class.java) { p.append(next,decode(next,playlist(member,rev="v2"))) }
        assertThrows(Failure::class.java) { p.append(q,final) }
    }
    @Test fun duplicateOccurrenceAndMisboundPageCannotAdvance() {
        val q = Query(Operation.PLAYLIST,id)
        val row = member.replaceFirst("{","""{"uid":"one",""")
        val first = decode(q,playlist(row,2))
        val next = first.next!!
        assertThrows(Failure::class.java) { first.append(next,decode(next,playlist(row,2))) }
        assertThrows(Failure::class.java) { first.append(next,decode(q,playlist(member,2))) }
        val changed = row.replace("one","two").replace("\"uri\"","\"_uri\"").replace("itemV2","itemV3")
        val complete = first.append(next,decode(next,playlist(changed,2)))
        assertEquals(2,complete.groups.getValue(Section.MEMBERS).size)
        assertNull(complete.next)
    }
    @Test fun membershipIsTypedAndAmbiguousUrisStayOut() {
        val other = track.replace("\"uri\"", "\"_uri\":\"spotify:track:$id2\",\"uri\"")
        val audio = member.replace(track,other)
        val video = member.replace(track,track.dropLast(1)+""","mediaType":"VIDEO"}""")
        val p = decode(Query(Operation.PLAYLIST,id),playlist("$audio,$video",2))
        assertTrue(p.groups.isEmpty())
        assertTrue(p.partial)
        assertEquals(2,p.rejected)
        assertNull(p.next)
    }
    @Test fun interruptedPagesResumePast100() = runBlocking {
        var fail = true
        val session = Discovery(MetadataSource { q ->
            if (q.offset == 100 && fail) throw Failure(Problem.NETWORK)
            playlist(List(20) { member }.joinToString(","),120)
        })
        var page = (session.load(Query(Operation.PLAYLIST,id)) as Outcome.Ready).page
        repeat(4) {
            val q = page.next!!
            page = page.append(q,(session.load(q) as Outcome.Ready).page)
        }
        val retry = page.next!!
        assertEquals(100,retry.offset)
        assertEquals(Outcome.Failed(Problem.NETWORK),session.load(retry))
        fail = false
        page = page.append(retry,(session.load(retry) as Outcome.Ready).page)
        assertEquals(120,page.groups.getValue(Section.MEMBERS).size)
        assertNull(page.next)
    }
    @Test fun allFilteredAndEmptyPages() {
        val q = Query(Operation.PLAYLIST,id)
        assertEquals(2,decode(q,playlist("null,null")).next?.offset)
        val stuck = decode(q,playlist(""))
        assertTrue(stuck.partial)
        assertNull(stuck.next)
    }
    @Test fun discographyUsesGroupsAsOffset() {
        val rows = """{"releases":{"items":[$album,${album.replace(id,id2)}]}}"""
        val page = sample(Operation.ARTIST_DISCOGRAPHY,"""{"discography":{"all":{"totalCount":2,"items":[$rows]}}}""")
        assertEquals(1,page.next?.offset)
        assertEquals(2,page.groups.getValue(Section.DISCOGRAPHY).size)
        assertEquals("MONTH",page.groups.getValue(Section.DISCOGRAPHY).first().precision)
    }
    @Test fun aggregateSearchAndMetadata() {
        val page = sample(Operation.SEARCH,"""{"tracksV2":{"totalCount":2,"items":[{"item":{"data":$track}}]},"artists":{"items":[{"data":$artist}]},"albumsV2":{"items":[{"data":$album}]}}""")
        assertEquals(3,page.groups.size)
        assertEquals(1,page.next?.offset)
        assertEquals(12345L,page.groups.getValue(Section.ARTISTS).single().listeners)
        assertEquals(123000L,page.groups.getValue(Section.TRACKS).single().durationMs)
        assertEquals("B",sample(Operation.ARTIST,artist).subject?.title)
        assertEquals("T",sample(Operation.TRACK,track).subject?.title)
    }
    @Test fun supplementalDataIsTyped() {
        assertEquals(Kind.ARTIST,sample(Operation.ARTIST_RELATED,"""{"relatedContent":{"relatedArtists":{"items":[$artist]}}}""").groups.getValue(Section.RELATED).single().key.kind)
        assertEquals(Kind.ALBUM,sample(Operation.SIMILAR_ALBUMS,"""{"items":[{"data":$album}]}""").groups.getValue(Section.RECOMMENDED).single().key.kind)
        assertEquals("São Paulo",sample(Operation.ARTIST_CONCERTS,"""{"concerts":{"items":[{"data":{"uri":"spotify:concert:$id","title":"Show","location":{"city":"São Paulo"}}}]}}""").groups.getValue(Section.EVENTS).single().credit)
        val credits = decode(Query(Operation.CREDITS,id),obj("""{"trackUri":"spotify:track:$id","roleCredits":[{"roleTitle":"Produção","artists":[{"name":"A"}]}]}"""))
        assertEquals("Produção · A",credits.notes.single())
        val profile = decode(Query(Operation.PROFILE,"abc"),obj("""{"uri":"spotify:user:abc","name":"A","recently_played_artists":[$artist]}"""))
        assertEquals(1,profile.groups.getValue(Section.RECENT_ARTISTS).size)
    }
    @Test fun podcastsAndAlbums() {
        val episode = """{"uri":"spotify:episode:$id","name":"Episode"}"""
        val show = sample(Operation.SHOW,"""{"uri":"spotify:show:$id","name":"Show"}""")
        val next = show.next!!
        val result = show.append(next,sample(Operation.SHOW_EPISODES,"""{"episodesV2":{"items":[{"entity":{"data":$episode}}]}}"""))
        assertEquals("Show",result.subject?.title)
        assertEquals(sample(Operation.EPISODE,episode).subject,result.groups.getValue(Section.EPISODES).single())
        val p = sample(Operation.ALBUM,album.dropLast(1)+""","tracksV2":{"items":[{"track":$track}]}}""")
        assertEquals("T",p.groups.getValue(Section.MEMBERS).single().title)
    }
    @Test fun batchIsOrderedAndCancellationPropagates() = runBlocking {
        var reads = 0
        val session = Discovery(MetadataSource { q ->
            reads++
            if (q.value == id2) throw Failure(Problem.RATE,120)
            obj("""{"data":{"trackUnion":$track}}""")
        })
        val q = Query(Operation.TRACK,id)
        val output = session.batch(listOf(q,q.copy(value=id2),q))
        assertEquals(2,reads)
        assertEquals(output.first(),output.last())
        assertEquals(Outcome.Failed(Problem.RATE,120),output[1])
        val cancelled = Discovery(MetadataSource { throw CancellationException() })
        assertTrue(runCatching { cancelled.load(q) }.exceptionOrNull() is CancellationException)
    }
    @Test fun revokedAndCrossEntityResponsesFail() = runBlocking {
        val q = Query(Operation.TRACK,id)
        val mismatch = Discovery(MetadataSource { obj("""{"data":{"trackUnion":$album}}""") })
        assertEquals(Outcome.Failed(Problem.SCHEMA),mismatch.load(q))
        var active = true
        val revoked = Discovery(MetadataSource { active = false; obj("{}") }) { active }
        assertEquals(Outcome.Failed(Problem.SESSION),revoked.load(q))
    }
}
