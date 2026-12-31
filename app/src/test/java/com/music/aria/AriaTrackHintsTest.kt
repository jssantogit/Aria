package com.music.aria

import com.music.aria.data.catalog.metadata.AriaTrackHints
import com.music.aria.data.providers.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaTrackHintsTest {
    private val row="""{"code":"BRABC2600001","title":"Canção","credit":"Banda","ms":180000,"refs":{"ams":["1"],"spotify":["s"]}}"""
    private fun parse(rows:String)=AriaTrackHints.parse("""{"schema":1,"observed":1000,"rows":[$rows]}""")
    @Test fun liveNativeValidation(){
        val index=parse(row)
        val hint=checkNotNull(index.find("cancao",1001))
        val live=CatalogSearchItem(CatalogNativeIdentity(BuiltInProviderKeys.SPOTIFY,
            CatalogSearchKind.TRACK,"s","br"),"Canção","Banda",durationMs=180050L)
        assertTrue(hint.accepts(live))
        assertFalse(hint.accepts(live.copy(durationMs=182001L)))
        assertFalse(hint.accepts(live.copy(title="Canção (Live)")))
        assertFalse(hint.accepts(live.copy(subtitle="Outra")))
        assertFalse(hint.accepts(live.copy(recordingIsrc="BRABC2600002")))
        assertNull(index.find("Canção",999))
        assertNull(index.find("Canção",1001+14*86400L))
    }
    @Test fun neverChooseBetweenAmbiguousRows(){
        val second=row.replace("00001","00002").replace("\"1\"","\"2\"").replace("\"s\"","\"t\"")
        assertNull(parse("$row,$second").find("Canção",1000))
        assertTrue(runCatching{parse("$row,$row")}.isFailure)
        assertTrue(runCatching{parse(row.replace(""","spotify":["s"]""",""))}.isFailure)
    }
    @Test fun readRealMergedAssetWhenSupplied(){
        val rootDir=System.getenv("ARIA_HINTS_PROJECT")?:return
        val source=File(rootDir,"app/src/devDebug/assets/aria-track-hints.json")
        val outputs=File(rootDir,"app/build/intermediates").walkTopDown().filter{
            it.name==source.name && it.path.contains("mergeDevDebugAssets")
        }.toList()
        assertTrue("Missing merged Android asset",outputs.isNotEmpty())
        val text=outputs.first().readText()
        assertEquals(source.readText(),text)
        val root=Json.parseToJsonElement(text).jsonObject
        val index=AriaTrackHints.parse(text)
        val rows=root.getValue("rows").jsonArray
        if(rows.isNotEmpty())assertTrue(rows.any{
            val item=it.jsonObject
            val title=item.getValue("title").jsonPrimitive.content
            val credit=item.getValue("credit").jsonPrimitive.content
            index.find("$title $credit",root.getValue("observed").jsonPrimitive.long)!=null
        })
    }
}
