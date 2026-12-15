package com.music.aria.acquisition.a0

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class A0ServerPolicyNoticeAuditTest {
    private fun int(n:Int)=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(n).array()
    private fun notice(vararg phrases:String):ByteArray {
        val payload=phrases.fold(int(phrases.size)) { acc,phrase ->
            val bytes=phrase.toByteArray(Charsets.UTF_8)
            acc+int(bytes.size)+bytes
        }
        return int(payload.size+4)+int(160)+payload
    }
    @Test fun reportsOnlyCoarseOverlapAndDoesNotExposePhrases() {
        val f=notice("Synthetic Artist","Other Name")
        assertEquals(A0ServerPolicyNoticeAudit.Status.POSSIBLE_OVERLAP,
            A0ServerPolicyNoticeAudit.inspect(f,"SYNTHETIC ARTIST - Song"))
        assertEquals(A0ServerPolicyNoticeAudit.Status.NO_OVERLAP,
            A0ServerPolicyNoticeAudit.inspect(f,"Another Artist - Song"))
        assertEquals(A0ServerPolicyNoticeAudit.Status.NO_OVERLAP,
            A0ServerPolicyNoticeAudit.inspect(notice(),"Any"))
    }
    @Test fun malformedAndUnrelatedMessagesStayDistinct() {
        assertNull(A0ServerPolicyNoticeAudit.inspect(int(4)+int(32),"Target"))
        assertEquals(A0ServerPolicyNoticeAudit.Status.MALFORMED,
            A0ServerPolicyNoticeAudit.inspect(int(8)+int(160)+int(Int.MAX_VALUE),"Target"))
        assertEquals(A0ServerPolicyNoticeAudit.Status.MALFORMED,
            A0ServerPolicyNoticeAudit.inspect(notice("x").copyOf(14),"Target"))
    }
    @Test fun policyNoticeDoesNotDisruptFollowingFrame() {
        val statuses=mutableListOf<A0ServerPolicyNoticeAudit.Status>()
        val ignored=mutableListOf<Int>()
        val reader=A0ProgressiveServerFrameReader(
            ByteArrayInputStream(notice("Synthetic")+int(4)+int(32)),
            "Synthetic Artist - Song",{ statuses.add(it) })
        assertNull(reader.readEvent { ignored.add(it) })
        assertNull(reader.readEvent { ignored.add(it) })
        assertEquals(listOf(A0ServerPolicyNoticeAudit.Status.POSSIBLE_OVERLAP),statuses)
        assertEquals(listOf(160,32),ignored)
        assertTrue(reader.atFrameBoundary)
    }
}
