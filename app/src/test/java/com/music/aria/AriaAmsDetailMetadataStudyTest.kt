package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Metadata field coverage only. No video, previews or streams requested. */
class AriaAmsDetailMetadataStudyTest{
    private fun JsonObject.o(key:String)=this[key] as? JsonObject
    private fun JsonObject.s(key:String)=(this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.a(key:String)=(this[key] as? JsonArray).orEmpty().mapNotNull{it as? JsonObject}
    private fun present(x:JsonElement?)=x!=null&&x!=JsonNull&&x.toString() !in setOf("\"\"","[]","{}")
    private fun shape(x:JsonElement?):String=when(x){
        is JsonObject->"object:"+x.entries.joinToString(","){(k,v)->k+"="+shape(v)}
        is JsonPrimitive->if(x.isString)"text:"+x.content.length+":markup="+x.content.contains('<') else "primitive"
        is JsonArray->"array:"+x.size
        else->"absent"
    }
    @Test fun detailMetadataCoverage():Unit=runBlocking{
        assumeTrue(System.getenv("ARIA_AMS_DETAIL_METADATA_STUDY")=="1")
        val key=BuiltInProviderKeys.APPLE_MUSIC_WEB
        val caps=setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CATALOG_SEARCH)
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ProviderDescriptor(key,caps,ProviderReadiness.READY)),caps.associateWith{listOf(ProviderChoice(key,true,0))}))
        val transport=AppleMusicWebPolicyTransport(admission=RateLimitedProviderTransport{gate})
        val gateway=AppleMusicWebEditorialGateway(AppleMusicWebCatalog(transport),gate)
        suspend fun search(kind:AppleMusicWebKind,query:String):List<AppleMusicWebItem> =
            when(val o=(gateway.search(kind,query,"br",limit=20) as? ProviderCallResult.Success)?.value?.outcome){
                is AppleMusicWebOutcome.Complete->o.value.items
                is AppleMusicWebOutcome.Partial->o.value.items
                else->emptyList()
            }
        suspend fun exact(path:String,id:String,kind:String,params:Map<String,String>):JsonObject? {
            val raw=try{withTimeout(90_000){transport.get(ProviderCapability.EDITORIAL_DISCOGRAPHY,path,params)}}
                catch(e:AppleMusicWebHttpException){
                    if(e.status in setOf(401,403,429))throw e
                    println("ARIA_AMS_DETAIL_METADATA unavailable=$kind status=${e.status}");return null
                }
            return (Json.parseToJsonElement(raw) as? JsonObject)?.a("data")?.singleOrNull{it.s("id")==id&&it.s("type")==kind}
        }
        var artists=0;var albums=0
        for(label in listOf("TWICE","Dream Theater","Miles Davis")){
            val row=search(AppleMusicWebKind.ARTIST,label).firstOrNull{it.title.equals(label,true)&&it.storefront=="br"}?:continue
            val id=row.id
            val exact=exact("/v1/catalog/br/artists/$id",id,"artists",mapOf("extend" to "artistBio,editorialArtwork,plainEditorialNotes","include" to "genres,station"))?:continue
            artists++
            val attr=exact.o("attributes")?:continue
            val stations=exact.o("relationships")?.o("station")?.a("data").orEmpty().filter{it.s("type")=="stations"}
            println("ARIA_AMS_DETAIL_METADATA artist=$label bio=${present(attr["artistBio"])} plain_notes=${present(attr["plainEditorialNotes"])} editorial_notes=${present(attr["editorialNotes"])} editorial_art=${present(attr["editorialArtwork"])} station_rel=${stations.size} station_attrs=${stations.count{it.o("attributes")!=null}} bio_shape=${shape(attr["artistBio"])} station_url_valid=${stations.count{st->com.music.aria.ui.screens.appleMusicWebVerifiedRouteUrl(st.o("attributes")?.s("url"),"apple_music_web:br:station:"+st.s("id"))!=null}}")
            for(view in listOf("compilation-albums","live-albums")){
                val page=exact("/v1/catalog/br/artists/$id",id,"artists",mapOf("views" to view))
                val typed=page?.o("views")?.o(view)?.a("data").orEmpty().filter{it.s("type")=="albums"}
                println("ARIA_AMS_DETAIL_METADATA artist=$label view=$view typed=${typed.size} next=${page?.o("views")?.o(view)?.s("next")!=null}")
            }
        }
        for((title,artist) in listOf("Get Up" to "NewJeans","Images and Words" to "Dream Theater","Kind of Blue" to "Miles Davis")){
            val row=search(AppleMusicWebKind.ALBUM,"$title $artist").firstOrNull{it.storefront=="br"&&it.artistName.equals(artist,true)&&
                (it.title.equals(title,true)||it.title.equals("$title - EP",true)||it.title.equals("$title - Single",true))}?:continue
            val id=row.id
            val exact=exact("/v1/catalog/br/albums/$id",id,"albums",mapOf("include" to "artists,genres,record-labels","extend" to "editorialArtwork,plainEditorialNotes"))?:continue
            albums++
            val attr=exact.o("attributes")?:continue
            val labels=exact.o("relationships")?.o("record-labels")?.a("data").orEmpty()
            val variants=(attr["audioVariants"] as? JsonArray).orEmpty().mapNotNull{(it as? JsonPrimitive)?.contentOrNull}
            println("ARIA_AMS_DETAIL_METADATA album=$title artist=$artist record_label=${present(attr["recordLabel"])} label_rel=${labels.size} audio_variants=${variants.joinToString(",")} plain_notes=${present(attr["plainEditorialNotes"])} editorial_notes=${present(attr["editorialNotes"])} editorial_art=${present(attr["editorialArtwork"])} record_label_shape=${shape(attr["recordLabel"])} notes_shape=${shape(attr["plainEditorialNotes"])}")
        }
        assertTrue("No real artist detail",artists>0);assertTrue("No real album detail",albums>0)
    }
}
