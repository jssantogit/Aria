package com.music.aria.acquisition.a0

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress

/**
 * Server-guided indirect P connection setup for the devDebug A0 one-shot search.
 * Inputs (including addresses relayed by legacy cleartext server TCP) are untrusted.
 * No disk, sharing, transfers, or background service.
 * Reference: Nicotine+ SLSKPROTOCOL, server code 18 and PeerInit code 0.
 */
internal object A0IndirectSearchWire {
    private const val MAX_SERVER_FRAME = 1_048_576
    private const val MAX_USERNAME_BYTES = 30

    internal data class Offer(
        val username: String,
        val address: InetAddress,
        val port: Int,
        val token: Int
    )

    /** A fully read but unsupported P offer; the next server frame remains aligned. */
    internal class RejectedPeerOffer : IOException("A0 server sent an unsupported P offer")

    /** Consume a complete server frame; callback gets only a numeric code, never its content. */
    fun readServerEvent(input: InputStream, onIgnoredCode: (Int) -> Unit = {}): Offer? {
        val size = le32(input)
        if (size !in 4..MAX_SERVER_FRAME) invalid()
        val code = le32(input)
        val payload = ByteArrayInputStream(exact(input, size - 4))
        if (code == 41) throw IOException("A0 login replaced; search session ended")
        if (code != 18) {
            onIgnoredCode(code)
            return null
        }

        return try {
        val username = field(payload)
        val type = field(payload)
        val ip = exact(payload, 4).reversedArray() // Nicotine+ unpack_ip uses reverse byte order.
        val port = le32(payload)
        val token = le32(payload)
        // Legacy Soulseek peers omit the modern optional 9-byte tail.
        // A partially present tail is malformed, and obfuscated sockets
        // remain unsupported rather than being silently used as cleartext.
        var privileged = 0
        var obfuscation = 0
        var obfuscatedPort = 0
        if (payload.available() > 0) {
            if (payload.available() != 9) invalid()
            privileged = payload.read()
            obfuscation = le32(payload)
            obfuscatedPort = le32(payload)
        }
        if (username.isEmpty() || username.length > MAX_USERNAME_BYTES ||
            username.any { it.code < 33 || it.code > 126 } ||
            type != "P" || token <= 0 || port !in 1..65535 ||
            privileged !in 0..1 || obfuscation != 0 || obfuscatedPort != 0 ||
            payload.available() != 0 || !publicIpv4(ip)
        ) invalid()
        Offer(username, InetAddress.getByAddress(ip), port, token)
        } catch (_: IOException) {
            // The envelope was completely read: refusing one malformed offer
            // must not lose subsequent messages on the authenticated socket.
            throw RejectedPeerOffer()
        }
    }

    /** Read one validated code-9 response; optionally skip ONE known stale frame. */
    fun readIndirectReply(
        input: InputStream,
        expectedSearchToken: Int,
        expectedPeerUsername: String,
        // Already validated against the search token and server-advertised peer.
        onValidatedParsedReply: ((A0SoulseekSearchResponse) -> Unit)? = null,
        acceptedSearchTokens: Set<Int> = setOf(expectedSearchToken),
        // Caller must bound socket timeout/deadline; never grants admission.
        skipKnownStaleReply: ((Int)->Boolean)? = null,
        onValidatedReply: ((ByteArray, String) -> Unit)? = null
    ): A0OneShotPublicSearchWire.Observation {
        require(expectedSearchToken > 0 && expectedPeerUsername.isNotBlank())
        fun readFrame():ByteArray {
            val length = le32(input)
            if (length !in 6..1_048_572) throw A0SoulseekSearchResponseParser.RejectedReply(
                A0SoulseekSearchResponseParser.FailureKind.FRAME_HEADER)
            return le32Bytes(length) + exact(input, length)
        }
        var frame=readFrame()
        val reply=try {
            A0SoulseekSearchResponseParser.parse(frame,acceptedSearchTokens)
        } catch(error:A0SoulseekSearchResponseParser.RejectedReply) {
            val stale=error.rejectedToken
            if(error.kind!=A0SoulseekSearchResponseParser.FailureKind.UNSOLICITED_TICKET ||
                stale==null || stale in acceptedSearchTokens ||
                skipKnownStaleReply?.invoke(stale)!=true)throw error
            // The prior frame was fully consumed. Never publish it, never
            // add its ticket to the active registry, never loop on stale data.
            frame=readFrame()
            A0SoulseekSearchResponseParser.parse(frame,acceptedSearchTokens)
        }
        if (reply.peerUsername != expectedPeerUsername) throw A0SoulseekSearchResponseParser.RejectedReply(
            A0SoulseekSearchResponseParser.FailureKind.PEER_MISMATCH)
        onValidatedParsedReply?.invoke(reply)
        onValidatedReply?.invoke(frame, expectedPeerUsername)
        val count = if (reply.hasFreeUploadSlot) reply.files.count { file ->
            file.sizeBytes in 1..(64L * 1024L * 1024L) &&
                file.remoteFilename.replace('\\', '/').substringAfterLast('/') ==
                    A0OneShotPublicSearchWire.TARGET_FILENAME
        } else 0
        return A0OneShotPublicSearchWire.Observation(
            untrustedFilenameMatches = count,
            untrustedResultCount = reply.files.size + reply.lockedFiles.size
        )
    }

    /** Indirect P socket first message: uint32 length=5, uint8 code=0, uint32 token. */
    fun pierceFirewall(token: Int): ByteArray {
        require(token > 0) { "A0 indirect token must be positive" }
        return le32Bytes(5) + byteArrayOf(0) + le32Bytes(token)
    }

    private fun publicIpv4(ip: ByteArray): Boolean {
        if (ip.size != 4) return false
        val a = ip[0].toInt() and 255
        val b = ip[1].toInt() and 255
        val c = ip[2].toInt() and 255
        return a in 1..223 && a != 10 && a != 127 &&
            !(a == 100 && b in 64..127) &&
            !(a == 169 && b == 254) &&
            !(a == 172 && b in 16..31) &&
            !(a == 192 && (b == 0 || b == 168)) &&
            !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100))) &&
            !(a == 203 && b == 0 && c == 113)
    }

    private fun field(input: ByteArrayInputStream): String {
        val size = le32(input)
        if (size !in 1..MAX_USERNAME_BYTES || size > input.available()) invalid()
        val bytes = exact(input, size)
        if (bytes.any { (it.toInt() and 255) !in 33..126 }) invalid()
        return String(bytes, Charsets.US_ASCII)
    }

    private fun le32Bytes(value: Int) = ByteArray(4) { i -> (value ushr (i * 8)).toByte() }
    private fun le32(input: InputStream): Int {
        val b = exact(input, 4)
        return (b[0].toInt() and 255) or ((b[1].toInt() and 255) shl 8) or
            ((b[2].toInt() and 255) shl 16) or ((b[3].toInt() and 255) shl 24)
    }
    private fun exact(input: InputStream, n: Int): ByteArray {
        val bytes = ByteArray(n)
        var offset = 0
        while (offset < n) {
            val received = input.read(bytes, offset, n - offset)
            if (received <= 0) throw EOFException("A0 incomplete server event")
            offset += received
        }
        return bytes
    }
    private fun invalid(): Nothing = throw IOException("Unsupported A0 indirect P offer")
}
