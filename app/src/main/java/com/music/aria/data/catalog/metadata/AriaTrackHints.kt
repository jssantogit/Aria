package com.music.aria.data.catalog.metadata

import android.content.res.AssetManager
import com.music.aria.data.providers.*
import com.music.aria.ui.ariaSearchFold
import kotlinx.serialization.json.*

/** Signed channel or bundled hints can narrow a live lookup. They never become graph claims. */
internal data class AriaTrackHint(
    val code:String, val title:String, val credit:String, val ms:Long,
    val refs:Map<ProviderKey,Set<String>>,
) {
    val query = "$title $credit"
    fun accepts(item:CatalogSearchItem):Boolean {
        val id=item.identity
        val duration=item.durationMs ?: return false
        if(id.kind!=CatalogSearchKind.TRACK || id.nativeId !in refs[id.provider].orEmpty())return false
        if(duration<=0 || kotlin.math.abs(duration-ms)>2000L)return false
        val reported=item.recordingIsrc?.replace("-","")?.uppercase()
        return (reported.isNullOrBlank() || reported==code) &&
            ariaSearchFold(item.title)==ariaSearchFold(title) &&
            ariaSearchFold(item.subtitle.orEmpty())==ariaSearchFold(credit)
    }
}

internal class AriaTrackHints private constructor(val observed:Long, hints:List<AriaTrackHint>) {
    private val byQuery=hints.flatMap{hint->
        listOf(hint.title,hint.query,hint.credit+" "+hint.title)
            .map{ariaSearchFold(it)}.distinct().map{it to hint}
    }.groupBy({it.first},{it.second})

    fun find(query:String,now:Long=System.currentTimeMillis()/1000L):AriaTrackHint? {
        if(observed<=0 || now<observed || now-observed>14*86400L)return null
        return byQuery[ariaSearchFold(query)]?.singleOrNull()
    }

    companion object {
        @Volatile private var active:AriaTrackHints?=null
        fun lookup(query:String)=active?.find(query)
        fun install(assets:AssetManager) {
            active=try{
                assets.open("aria-track-hints.json").bufferedReader().use{parse(it.readText())}
            }catch(_:Exception){null}
        }
        fun parse(text:String):AriaTrackHints {
            val root=Json.parseToJsonElement(text).jsonObject
            require(root.getValue("schema").jsonPrimitive.int==1)
            val sources=mapOf("ams" to BuiltInProviderKeys.APPLE_MUSIC_WEB,
                "spotify" to BuiltInProviderKeys.SPOTIFY,"youtube_music" to BuiltInProviderKeys.YOUTUBE_MUSIC)
            val seen=mutableSetOf<Pair<ProviderKey,String>>()
            val codes=mutableSetOf<String>()
            val pattern=Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
            val hints=root.getValue("rows").jsonArray.also{require(it.size<=4096)}.mapNotNull{element->
                val row=element.jsonObject
                fun field(key:String)=row.getValue(key).jsonPrimitive.also{require(it.isString)}.content
                val refs=row.getValue("refs").jsonObject.entries.associate{(name,list)->
                    val provider=sources.getValue(name)
                    val ids=list.jsonArray.map{require(it.jsonPrimitive.isString);it.jsonPrimitive.content}.toSet()
                    require(ids.size==list.jsonArray.size && ids.size<=128)
                    require(ids.isNotEmpty() && ids.all{it.isNotBlank() && seen.add(provider to it)})
                    provider to ids
                }
                val hint=AriaTrackHint(field("code"),field("title"),field("credit"),row.getValue("ms").jsonPrimitive.long,refs)
                require(refs.size>=2 && BuiltInProviderKeys.APPLE_MUSIC_WEB in refs)
                require(pattern.matches(hint.code) && codes.add(hint.code) && hint.ms>0)
                hint.takeIf{it.query.length<=200 && ariaSearchFold(it.title).isNotBlank() && ariaSearchFold(it.credit).isNotBlank()}
            }
            return AriaTrackHints(root.getValue("observed").jsonPrimitive.long,hints)
        }
    }
}
