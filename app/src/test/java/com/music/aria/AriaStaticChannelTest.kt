package com.music.aria
import com.music.aria.data.catalog.metadata.*
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Test
import org.junit.Assert.*

class AriaStaticChannelTest {
    private val key=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
    private fun envelope(seq:Long,gen:String="a".repeat(64),familyNames:List<String> = listOf("catalog","genre","entities","lookup"),extra:String=""):ByteArray {
        val families=familyNames.mapIndexed{i,f->
            val n=i*3+1
            """ "$f":{"root":{"id":$n,"size":1024},"root_sha256":"${"b".repeat(64)}","signature":{"id":${n+1},"size":71},"packs":{"catalog-pack-00000.bin":{"id":${n+2},"size":1000000000}}} """
        }.joinToString(",")
        val data="""{"schema":2,"scope":"aria_static_channel_v2","sequence":$seq,"generation":"$gen","families":{$families},"genre_routes":{"progressive metal":"progressive-metal"}$extra}""".toByteArray()
        val sig=Signature.getInstance("SHA256withECDSA").run{initSign(key.private);update(data);sign()}
        return """{"payload":"${Base64.getEncoder().encodeToString(data)}","signature":"${Base64.getEncoder().encodeToString(sig)}"}""".toByteArray()
    }
    private class Mem:AriaStaticChannelStore{
        var bytes:ByteArray?=null;var fail=false
        override fun read()=bytes
        override fun commit(envelope:ByteArray):Boolean{if(fail)return false;bytes=envelope;return true}
    }
    @Test fun verificationRequiresCompleteSignedGeneration(){
        assertEquals(1L,AriaStaticChannel.verify(envelope(1),key.public)?.sequence)
        assertNull(AriaStaticChannel.verify(envelope(1,familyNames=listOf("catalog","genre")),key.public))
        assertNull(AriaStaticChannel.verify(envelope(1).apply{this[20]='!'.code.toByte()},key.public))
    }
    @Test fun automaticUpgradeAndNoDowngradeAcrossProcessRestart(){
        val s=Mem();val u=AriaStaticChannelUpdater(key.public,s)
        var network=0
        assertEquals(1L,u.prepare(0,1,{true},{network++;envelope(1)},{true})?.sequence)
        assertEquals(1L,u.prepare(1000,1,{true},{network++;envelope(2)},{true})?.sequence)
        assertEquals(1,network)
        val later=AriaStaticChannelUpdater(key.public,s)
        assertEquals(2L,later.prepare(0,1,{true},{envelope(2,"c".repeat(64))},{true})?.sequence)
        assertEquals(2L,AriaStaticChannelUpdater(key.public,s).prepare(0,1,{true},{envelope(1)},{true})?.sequence)
    }
    @Test fun incompleteFailedOrRevokedUpdateRetainsOld(){
        val s=Mem();val u=AriaStaticChannelUpdater(key.public,s)
        u.prepare(0,1,{true},{envelope(1)},{true})
        assertEquals(1L,u.prepare(1,1,{true},{envelope(2)},{false},force=true)?.sequence)
        s.fail=true
        assertEquals(1L,u.prepare(2,1,{true},{envelope(2)},{true},force=true)?.sequence)
        var allowed=true
        assertNull(u.prepare(3,1,{allowed},{envelope(2)},{allowed=false;true},force=true))
        assertEquals(1L,AriaStaticChannel.verify(s.bytes!!,key.public)?.sequence)
    }
    @Test fun sameSequenceDifferentPayloadAndCorruptFloorRejected(){
        val s=Mem();val u=AriaStaticChannelUpdater(key.public,s)
        u.prepare(0,1,{true},{envelope(1)},{true})
        assertEquals("a".repeat(64),u.prepare(1,1,{true},{envelope(1,"c".repeat(64))},{true},force=true)?.generation)
        s.bytes=byteArrayOf(1,2,3)
        assertNull(u.prepare(2,1,{true},{envelope(2)},{true},force=true))
    }
    @Test fun initialFailureHasShortRetryAndPreservesVerifiedFloor(){
        val s=Mem();val u=AriaStaticChannelUpdater(key.public,s)
        val trace=mutableListOf<String>();var network=0
        assertNull(u.prepare(0,1,{true},{network++;null},{true},observe={trace+=it}))
        assertTrue("channel_fetch_failed" in trace)
        assertNull(u.prepare(1000,1,{true},{network++;envelope(1)},{true}))
        assertEquals(1,network)
        assertEquals(1L,u.prepare(30_000,1,{true},{network++;envelope(1)},{true})?.sequence)
        assertEquals(2,network)
        assertEquals(1L,u.prepare(31_000,1,{true},{network++;null},{true},force=true)?.sequence)
    }
    @Test fun routeDisposedDuringAdmissionDoesNotPenalizeNextVisibleRoute(){
        val s=Mem();val u=AriaStaticChannelUpdater(key.public,s)
        var allowed=true;var checks=0
        assertNull(u.prepare(0,1,{allowed},{checks++;allowed=false;null},{true}))
        allowed=true
        assertNull(u.prepare(1,1,{allowed},{checks++;envelope(1)},{allowed=false;false}))
        allowed=true
        assertEquals(1L,u.prepare(2,1,{allowed},{checks++;envelope(1)},{true})?.sequence)
        assertEquals(3,checks)
    }
    @Test fun signedTrackUpdateSurvivesFailureAndRejectsDowngrade(){
        val mem=Mem()
        val updater=AriaStaticChannelUpdater(key.public,mem)
        fun change(sequence:Long,at:Long,generation:String="a".repeat(64)):AriaStaticChannel?{
            val extra=""","track_hints":{"schema":1,"generation":"$generation","observed":$at,"rows":[] }"""
            return updater.prepare(1,1,{true},{envelope(sequence,extra=extra)},{true},force=true)
        }
        assertEquals(40L,change(1,40)?.trackHints?.observed)
        assertEquals(1L,change(2,39)?.sequence)
        assertEquals(1L,change(2,41,"b".repeat(64))?.sequence)
        assertEquals(1L,change(2,Long.MAX_VALUE)?.sequence)
        mem.fail=true
        assertEquals(1L,change(2,41)?.sequence)
        mem.fail=false
        assertEquals(2L,change(2,41)?.sequence)
        val restarted=AriaStaticChannelUpdater(key.public,mem)
        assertEquals(41L,restarted.prepare(1,1,{true},{null},{true})?.trackHints?.observed)
        assertNull(restarted.prepare(1,1,{false},{null},{true}))
    }
    @Test fun verifyRemotePreviewAgainstAndroidAsset(){
        val project=System.getenv("ARIA_HINTS_PROJECT")?:return
        val dir=java.io.File(System.getenv("RUNNER_TEMP"),"remote-track-channel")
        val source=java.io.File(project,"app/src/devDebug/assets/aria-track-hints.json")
        val local=kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val rows=local.getValue("rows") as kotlinx.serialization.json.JsonArray
        if(rows.isEmpty())return
        val key=java.security.KeyFactory.getInstance("EC").generatePublic(
            java.security.spec.X509EncodedKeySpec(java.io.File(dir,"preview.der").readBytes()))
        val channel=checkNotNull(AriaStaticChannel.verify(java.io.File(dir,"preview.json").readBytes(),key))
        val hints=checkNotNull(channel.trackHints)
        assertEquals(local.getValue("observed").toString().toLong(),hints.observed)
        assertTrue(rows.any{element->
            val r=element as kotlinx.serialization.json.JsonObject
            fun str(k:String)=(r.getValue(k) as kotlinx.serialization.json.JsonPrimitive).content
            hints.find(str("title")+" "+str("credit"),hints.observed)?.code==str("code")
        })
    }
}
