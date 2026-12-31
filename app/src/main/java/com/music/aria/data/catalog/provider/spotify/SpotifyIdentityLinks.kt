package com.music.aria.data.catalog.provider.spotify

import com.music.aria.data.catalog.metadata.MusicBrainzAppleArtistUrlResolver
import com.music.aria.data.catalog.metadata.MusicBrainzClient
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRequestTicket
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*

private val spotifyMbidPattern=Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
private val mbRoute=Regex("catalog:(ARTIST|RELEASE|RECORDING):([0-9a-fA-F-]{36})")
private val appleArtistRoute=Regex("(?:apple_music_web|itunes):([a-z]{2}):artist:([1-9][0-9]{0,17})")

internal data class SpotifyMbSubject(val entity: String,val mbid: String,val kind: Kind)
internal fun spotifyMbSubject(route: String?): SpotifyMbSubject? {
    val match=mbRoute.matchEntire(route.orEmpty()) ?: return null
    val id=match.groupValues[2].lowercase(Locale.ROOT).takeIf(spotifyMbidPattern::matches) ?: return null
    return when(match.groupValues[1]){
        "ARTIST" -> SpotifyMbSubject("artist",id,Kind.ARTIST)
        "RELEASE" -> SpotifyMbSubject("release",id,Kind.ALBUM)
        "RECORDING" -> SpotifyMbSubject("recording",id,Kind.TRACK)
        else -> null
    }
}

/** Official MusicBrainz Artist/Release/Recording-URL streaming relation IDs.
 * A release group is not a concrete edition. See musicbrainz.org/relationships. */
private val relationTypes=mapOf(
    "artist" to setOf("769085a1-c2f7-4c24-a532-2375a77693bd","63cc5d1f-f096-4c94-a43f-ecb32ea94161"),
    "release" to setOf("08445ccf-7b99-4438-9f9a-fb9ac18099ee","320adf26-96fa-4183-9045-1f5f32f833cb"),
    "recording" to setOf("7e41ef12-a124-4324-afdb-fdbae687a89c","b5f3058a-666c-406f-aafb-f9249fc7b122")
)
internal data class SpotifyLinkEvidence(val key: Key?)

/** Null is malformed, a valid null key means missing/ambiguous evidence.
 * The exact requested MBID, typed active forward relations and exact Spotify
 * host/ID must agree. No title search or recording/edition identity merge. */
internal fun parseSpotifyMbLink(subject: SpotifyMbSubject,response: String): SpotifyLinkEvidence? {
    if (!spotifyMbidPattern.matches(subject.mbid) || response.length > 2_000_000) return null
    val types=relationTypes[subject.entity] ?: return null
    val expected=when(subject.entity){"artist"->Kind.ARTIST;"release"->Kind.ALBUM;"recording"->Kind.TRACK;else->return null}
    if(subject.kind!=expected)return null
    val root=runCatching{Json.parseToJsonElement(response) as? JsonObject}.getOrNull() ?: return null
    fun JsonObject.str(k:String)=(get(k) as? JsonPrimitive)?.contentOrNull
    if(root.str("id")?.lowercase(Locale.ROOT)!=subject.mbid)return null
    val relations=root["relations"] as? JsonArray ?: return null
    if(relations.size>250)return null
    val keys=linkedSetOf<Key>()
    for(node in relations){
        val link=node as? JsonObject ?: return null
        if (link.str("type-id") !in types || link.str("ended")=="true") continue
        if(link.str("target-type")!="url" || link.str("direction")!="forward")return null
        val attrs=link["attributes"] as? JsonArray
        if(attrs?.any{(it as? JsonPrimitive)?.contentOrNull.equals("video",true)}==true)continue
        val url=(link["url"] as? JsonObject)?.str("resource") ?: return null
        if(url.length>600||url.any(Char::isISOControl))return null
        val host=runCatching{java.net.URI(url).host}.getOrNull()
        if(host!="open.spotify.com")continue
        val key=Key.parse(url) ?: return null
        if(key.kind!=expected)return null
        keys+=key
    }
    return SpotifyLinkEvidence(keys.singleOrNull())
}

internal fun interface SpotifyMbLookup { suspend fun lookup(entity:String,mbid:String):String }
internal fun interface SpotifyAppleArtistLookup { suspend fun lookup(id:Long,market:String,url:String):String? }

/** Visible detail only. Reuse the existing MusicBrainz identity gate, with a
 * short bounded cache tied to its exact revision. No new account transport. */
internal class SpotifyIdentityLinks(
    private val source:SpotifyMbLookup=SpotifyMbLookup { entity,mbid ->
        MusicBrainzClient().get("$entity/$mbid",mapOf("fmt" to "json","inc" to "url-rels"),capability=ProviderCapability.IDENTITY)
    },
    private val reverse:SpotifyAppleArtistLookup=SpotifyAppleArtistLookup { id,market,url ->
        MusicBrainzAppleArtistUrlResolver().resolve(id,market,url)
    },
    private val clock:()->Long=System::currentTimeMillis,
) {
    private data class Cached(val gate:ProviderPolicyGate,val ticket:ProviderRequestTicket,
        val at:Long,val evidence:SpotifyLinkEvidence)
    private val cache=LinkedHashMap<SpotifyMbSubject,Cached>(128,0.75f,true)
    private data class CachedAlias(val gate:ProviderPolicyGate,val ticket:ProviderRequestTicket,val at:Long,val subject:SpotifyMbSubject)
    private val aliases=LinkedHashMap<String,CachedAlias>(128,0.75f,true)
    private val workers=Semaphore(1)
    suspend fun resolve(route:String?,kind:Kind,gate:ProviderPolicyGate?,ticket:ProviderRequestTicket?,
        allowed:()->Boolean):Key? {
        if(!allowed())return null
        Key.parse(route)?.let{return it.takeIf{it.kind==kind}}
        if(gate==null||ticket==null||ticket.capability!=ProviderCapability.IDENTITY||
            ticket.key!=BuiltInProviderKeys.MUSICBRAINZ)return null
        fun current()=allowed()&&gate.accept(ticket)
        if(!current())return null
        return workers.withPermit {
            if(!current())return@withPermit null
            val subject=spotifyMbSubject(route) ?: run {
                if(kind!=Kind.ARTIST)return@withPermit null
                val apple=appleArtistRoute.matchEntire(route.orEmpty()) ?: return@withPermit null
                val market=apple.groupValues[1];val id=apple.groupValues[2].toLongOrNull() ?: return@withPermit null
                val aliasKey="$market:$id"
                val alias=synchronized(aliases){aliases[aliasKey]}?.takeIf{
                    it.gate===gate && it.ticket==ticket && clock()-it.at in 0L until 6L*60*60*1000
                }
                if(alias!=null)alias.subject else {
                    val mbid=try{reverse.lookup(id,market,"https://music.apple.com/$market/artist/$id")}
                        catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                    val exact=mbid?.lowercase(Locale.ROOT)?.takeIf(spotifyMbidPattern::matches) ?: return@withPermit null
                    if(!current())return@withPermit null
                    val linked=SpotifyMbSubject("artist",exact,Kind.ARTIST)
                    synchronized(aliases){
                        aliases[aliasKey]=CachedAlias(gate,ticket,clock(),linked)
                        while(aliases.size>128)aliases.remove(aliases.keys.first())
                    }
                    linked
                }
            }
            if(subject.kind!=kind||!current())return@withPermit null
            val existing=synchronized(cache){cache[subject]}?.takeIf {
                it.gate===gate && it.ticket==ticket && clock()-it.at in 0L until 6L*60*60*1000
            }
            if(existing!=null)return@withPermit existing.evidence.key.takeIf{current()}
            val body=try{source.lookup(subject.entity,subject.mbid)}
                catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){return@withPermit null}
            if(!current())return@withPermit null
            val evidence=parseSpotifyMbLink(subject,body) ?: return@withPermit null
            if(!current())return@withPermit null
            synchronized(cache){
                cache[subject]=Cached(gate,ticket,clock(),evidence)
                while(cache.size>128)cache.remove(cache.keys.first())
            }
            evidence.key.takeIf{current()}
        }
    }
}
