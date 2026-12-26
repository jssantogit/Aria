package com.music.aria
import com.music.aria.data.catalog.metadata.AriaPagedCandidatePin
import org.junit.Assert.*
import org.junit.Test
class AriaPagedCandidatePinTest{
    private fun pin(packId:Int=3,scope:String="private_paged_candidate_dev_only")="""{
       "schema":1,"scope":"$scope","generation":"${"a".repeat(64)}","root_sha256":"${"b".repeat(64)}",
       "assets":[{"name":"catalog-root.json","id":1,"size":1000},{"name":"catalog-signature.der","id":2,"size":71},
       {"name":"catalog-pack-00000.bin","id":$packId,"size":1024}],
       "genre_routes":{"progressive metal":"11111111-1111-1111-1111-111111111111"}
    }""".toByteArray()
    @Test fun exactDevPinOnly(){
        val p=AriaPagedCandidatePin.parse(pin())!!
        assertEquals(1L,p.root.id);assertEquals(1024L,p.packs.getValue("catalog-pack-00000.bin").size)
        assertNull(AriaPagedCandidatePin.parse(pin(2)))
        assertNull(AriaPagedCandidatePin.parse(pin(scope="production")))
    }
}
