package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.DeflaterOutputStream

class A0IndirectSearchWireTest {
    @Test fun serverConnectToPeerPHasPublicReversedIpv4AndBoundedFields() {
        val event = requireNotNull(A0IndirectSearchWire.readServerEvent(ByteArrayInputStream(offer())))
        assertEquals("peer", event.username)
        assertEquals("8.8.4.4", event.address.hostAddress)
        assertEquals(4815, event.port)
        assertEquals(31415, event.token)
    }

    @Test fun ignoresOtherServerFramesAndKeepsFrameAlignment() {
        val stream = ByteArrayInputStream(frame(64, byteArrayOf(1, 2)) + offer())
        val ignored = mutableListOf<Int>()
        assertNull(A0IndirectSearchWire.readServerEvent(stream) { ignored.add(it) })
        assertEquals(listOf(64), ignored)
        assertEquals(31415, A0IndirectSearchWire.readServerEvent(stream)!!.token)
    }

    @Test fun rejectsFChannelsPrivateAddressesObfuscationAndZeroToken() {
        val unsafe = listOf(
            offer(type="F"), offer(ip=byteArrayOf(1, 0, 0, 127)),
            offer(ip=byteArrayOf(1, 1, 168.toByte(), 192.toByte())),
            offer(ip=byteArrayOf(1, 64, 64, 100)),
            offer(ip=byteArrayOf(8, 8, 8, 10)),
            offer(ip=byteArrayOf(1, 2, 3, 224.toByte())),
            offer(token=0), offer(port=0), offer(obfuscation=1),
            offer(extra=byteArrayOf(7)),
            offer(username="p".repeat(31))
        )
        for (packet in unsafe) reject { A0IndirectSearchWire.readServerEvent(ByteArrayInputStream(packet)) }
    }

    @Test fun malformedOrTooLargeServerEventFailsClosed() {
        for (packet in listOf(le(1), le(1_048_577), le(30) + le(18) + byteArrayOf(1))) {
            reject { A0IndirectSearchWire.readServerEvent(ByteArrayInputStream(packet)) }
        }
        reject { A0IndirectSearchWire.readServerEvent(ByteArrayInputStream(frame(41, byteArrayOf()))) }
    }

    @Test fun rejectedIndirectOfferDoesNotLoseAlignmentForSubsequentFrame() {
        val source = ByteArrayInputStream(offer(type="F") + offer())
        try {
            A0IndirectSearchWire.readServerEvent(source)
            fail("Invalid P negotiation was accepted")
        } catch (_: A0IndirectSearchWire.RejectedPeerOffer) {
            // A complete rejected frame must not poison the remaining stream.
        }
        assertEquals(31415, A0IndirectSearchWire.readServerEvent(source)!!.token)
    }

    @Test fun ignoredEventCallbackReceivesOnlyCodeNotPayload() {
        val source = ByteArrayInputStream(frame(102, byteArrayOf(27, 45, 87)))
        val codes = mutableListOf<Int>()
        assertNull(A0IndirectSearchWire.readServerEvent(source, codes::add))
        assertEquals(listOf(102), codes)
    }

    @Test fun pierceFirewallHasSingleByteInitCodeAndTokenButDoesNotRequestFile() {
        assertArrayEquals(le(5) + byteArrayOf(0) + le(31415), A0IndirectSearchWire.pierceFirewall(31415))
        try { A0IndirectSearchWire.pierceFirewall(0); fail("zero token") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun indirectResponseUsesSearchTokenAndServerClaimedUsernameWithoutLeakingMetadata() {
        val result = A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(searchReply("peer", 72, "secret\\Ringingsound.wav")), 72, "peer"
        )
        assertEquals(1, result.untrustedFilenameMatches)
        assertEquals(1, result.untrustedResultCount)
        assertFalse(result.toString().contains("secret"))
        assertFalse(result.toString().contains("peer"))
        for (packet in listOf(
            searchReply("peer", 73, "secret\\Ringingsound.wav"),
            searchReply("other", 72, "secret\\Ringingsound.wav"),
            le(1_500_000),
            searchReply("peer", 72, "secret\\different.wav").copyOf(7)
        )) reject { A0IndirectSearchWire.readIndirectReply(ByteArrayInputStream(packet), 72, "peer") }
        val unrelated = A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(searchReply("peer", 72, "other.wav")), 72, "peer"
        )
        assertEquals(0, unrelated.untrustedFilenameMatches)
        assertEquals(1, unrelated.untrustedResultCount)
    }

    @Test fun validatedIndirectReplyCanFeedSearchCandidateHandoff() {
        var observed=0
        val result=A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(searchReply("peer",72,"Ringingsound.wav")),
            72,"peer"
        ) { framed, username ->
            assertEquals("peer",username)
            assertEquals(username,A0SoulseekSearchResponseParser.parse(framed,72).peerUsername)
            observed++
        }
        assertEquals(1,observed)
        assertEquals(1,result.untrustedResultCount)

        observed=0
        reject {
            A0IndirectSearchWire.readIndirectReply(
                ByteArrayInputStream(searchReply("another",72,"Ringingsound.wav")),
                72,"peer"
            ) { _, _ -> observed++ }
        }
        assertEquals(0,observed)
    }

    @Test fun parsedCallbackReceivesValidatedIndirectReplyOnlyOnce() {
        var observed=0
        val answer=A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(searchReply("peer",72,"Ringingsound.wav")),
            72,"peer",onValidatedParsedReply={ parsed ->
                observed++
                assertEquals("peer",parsed.peerUsername)
                assertEquals(72,parsed.token)
                assertEquals(1,parsed.files.size)
            })
        assertEquals(1,observed)
        assertEquals(1,answer.untrustedResultCount)
        observed=0
        reject {
            A0IndirectSearchWire.readIndirectReply(
                ByteArrayInputStream(searchReply("other",72,"Ringingsound.wav")),
                72,"peer",onValidatedParsedReply={ observed++ })
        }
        assertEquals(0,observed)
    }

    @Test fun indirectReplyFromSecondaryTicketNeedsExplicitRegistration() {
        val payload=searchReply("peer",73,"Music\\\\Boy In Luv.flac")
        reject { A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(payload),72,"peer") }
        assertEquals(1,A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(payload),72,"peer",
            acceptedSearchTokens=setOf(72,73)).untrustedResultCount)
        reject { A0IndirectSearchWire.readIndirectReply(
            ByteArrayInputStream(payload),72,"peer",
            acceptedSearchTokens=setOf(72,74)) }
    }
    @Test fun legacyConnectToPeerWithoutExtendedFieldsRemainsDiscoverable() {
        // Older Soulseek clients advertise only the original five fields.
        val legacy = frame(18,
            field("peer") + field("P") + byteArrayOf(4,4,8,8) +
                le(4815) + le(31415))
        val event = requireNotNull(
            A0IndirectSearchWire.readServerEvent(ByteArrayInputStream(legacy))
        )
        assertEquals("peer", event.username)
        assertEquals("8.8.4.4", event.address.hostAddress)
        assertEquals(4815, event.port)
        assertEquals(31415, event.token)
        // Partial optional tail must still fail closed.
        reject { A0IndirectSearchWire.readServerEvent(
            ByteArrayInputStream(frame(18,
                field("peer") + field("P") + byteArrayOf(4,4,8,8) +
                    le(4815) + le(31415) + byteArrayOf(1,2)))
        ) }
    }

    @Test fun delayedPriorAndUnknownRepliesCannotPoisonCurrentCorrelation() {
        val recent=A0RecentSearchTickets(3)
        recent.record(71)
        val active=A0SearchTicketRegistry(72)
        recent.record(72)
        assertTrue(active.register(73))
        recent.record(73)
        // Each packet represents a separately accepted P connection. No
        // network, credentials, peer reuse or acceptance of stale tickets.
        val rejected=mutableListOf<String>()
        val accepted=mutableListOf<Int>()
        for(token in listOf(71,999,73,71,72)) {
            try {
                A0IndirectSearchWire.readIndirectReply(
                    ByteArrayInputStream(searchReply("peer",token,"Ringingsound.wav")),
                    72,"peer",acceptedSearchTokens=active.accepted,
                    onValidatedParsedReply={ parsed ->
                        accepted.add(parsed.token)
                        active.creditValidated(parsed.token,parsed.files.size)
                    })
            } catch(error:A0SoulseekSearchResponseParser.RejectedReply) {
                assertEquals(A0SoulseekSearchResponseParser.FailureKind.UNSOLICITED_TICKET,error.kind)
                rejected.add(if(error.rejectedToken?.let(recent::wasSent)==true)
                    "PRIOR_SESSION_TICKET" else "UNSOLICITED_TICKET")
            }
        }
        assertEquals(listOf("PRIOR_SESSION_TICKET","UNSOLICITED_TICKET","PRIOR_SESSION_TICKET"),rejected)
        assertEquals(listOf(73,72),accepted)
        assertEquals(listOf(1,1,0),active.responseCounts())
        assertEquals(listOf(1,1,0),active.publicFileCounts())
    }

    private fun offer(
        username:String="peer", type:String="P", ip:ByteArray=byteArrayOf(4,4,8,8),
        port:Int=4815, token:Int=31415, obfuscation:Int=0,
        extra:ByteArray=byteArrayOf()
    ):ByteArray = frame(18,
        field(username) + field(type) + ip + le(port) + le(token) + byteArrayOf(0) +
            le(obfuscation) + le(0) + extra)

    private fun searchReply(user:String, token:Int, filename:String):ByteArray {
        val payload = field(user) + le(token) + le(1) + byteArrayOf(1) + field(filename) +
            long(27000) + field("wav") + le(0) + byteArrayOf(1) + le(120000) +
            le(0) + le(0) + le(0)
        val zipped = ByteArrayOutputStream().apply {
            DeflaterOutputStream(this).use { it.write(payload) }
        }.toByteArray()
        return frame(9, zipped)
    }
    private fun frame(code:Int, body:ByteArray)=le(4+body.size)+le(code)+body
    private fun le(n:Int)=ByteArray(4){(n ushr (it*8)).toByte()}
    private fun long(n:Long)=ByteArray(8){(n ushr (it*8)).toByte()}
    private fun field(s:String):ByteArray = s.toByteArray(Charsets.UTF_8).let { le(it.size)+it }
    private fun reject(f:()->Unit) {
        try { f(); fail("must reject") }
        catch (_:IOException) {}
    }
}
