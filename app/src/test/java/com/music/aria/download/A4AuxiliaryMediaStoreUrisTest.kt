package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4AuxiliaryMediaStoreUrisTest {
    private fun entry(
        id:String,
        phase:A3AcquisitionLedger.Phase,
        uri:String?,
        auxiliary:Boolean=true,
        bytes:Long?=1024L,
    )=A3AcquisitionLedger.Entry(
        id=id,phase=phase,contentUri=uri,byteCount=bytes,auxiliaryOnly=auxiliary
    )

    @Test fun onlyCurrentReadableAvailableCompanionsAreHidden() {
        val uri="content://media/external/audio/media/42"
        val current=entry("current",A3AcquisitionLedger.Phase.AVAILABLE,uri)
        val stale=entry("stale",A3AcquisitionLedger.Phase.AVAILABLE,
            "content://media/external/audio/media/43")
        val failed=entry("failed",A3AcquisitionLedger.Phase.FAILED,
            "content://media/external/audio/media/44")
        val primary=entry("primary",A3AcquisitionLedger.Phase.AVAILABLE,
            "content://media/external/audio/media/45",auxiliary=false)
        val observed=mutableListOf<String>()
        val result=A4AuxiliaryMediaStoreUris.from(listOf(current,stale,failed,primary)) { raw,_ ->
            observed+=raw
            raw==uri
        }
        assertEquals(setOf(uri),result)
        assertEquals(listOf(uri,"content://media/external/audio/media/43"),observed)
    }

    @Test fun unreadableAvailableCompanionDoesNotHideLibraryRow() {
        val uri="content://media/external/audio/media/42"
        assertTrue(A4AuxiliaryMediaStoreUris.from(
            listOf(entry("unreadable",A3AcquisitionLedger.Phase.AVAILABLE,uri))
        ) { _,_ -> false }.isEmpty())
    }
}
