package com.music.aria.download

import com.music.aria.data.model.Song
import org.junit.Assert.*
import org.junit.Test

class A4AcquisitionProductPolicyTest {
    @Test fun automaticIsAvailableInProductionAndDevDebugOnly() {
        assertTrue(A4AcquisitionAvailability.automaticFor("prod",false))
        assertTrue(A4AcquisitionAvailability.automaticFor("dev",true))
        assertFalse(A4AcquisitionAvailability.automaticFor("dev",false))
        assertFalse(A4AcquisitionAvailability.automaticFor("other",true))
    }
    @Test fun unresolvedExplicitRequestStillUsesStructuredNeutralDirectory() {
        val entry=SoulseekBatchPlan.Entry("legacy","ILLIT - Magnetic",null,160)
        val song=Song("legacy","Magnetic","ILLIT",null)
        val p=A4UnresolvedStoragePlan.from(entry,song,"flac")
        assertEquals(listOf("Sem gênero","Sem subgênero","ILLIT","Lançamentos","Faixas avulsas"),p.directories)
        assertEquals("Magnetic.flac",p.fileName)
    }
}
