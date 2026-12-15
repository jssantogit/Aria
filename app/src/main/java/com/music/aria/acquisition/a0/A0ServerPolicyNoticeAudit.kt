package com.music.aria.acquisition.a0

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Server code 160 is a policy notification, NOT an explicit rejection of
 * the current query. Observe only a coarse canonical-target overlap.
 * Never persist, expose, log or use the phrases to construct queries.
 * No change to search or selection behavior; no bypass of server policy.
 */
internal object A0ServerPolicyNoticeAudit {
    enum class Status { NOT_RECEIVED, NO_OVERLAP, POSSIBLE_OVERLAP, MALFORMED }

    fun inspect(frame:ByteArray, canonicalTarget:String):Status? {
        if(frame.size<8)return null
        val buf=ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val length=buf.int
        if(buf.int!=160)return null
        if(length!=frame.size-4 || length !in 8..1_048_576)
            return Status.MALFORMED
        return try {
            val count=buf.int
            if(count !in 0..4096)return Status.MALFORMED
            val target=canonicalTarget.lowercase(Locale.ROOT)
            var overlap=false
            repeat(count) {
                if(buf.remaining()<4)return Status.MALFORMED
                val size=buf.int
                if(size !in 1..4096 || size>buf.remaining())
                    return Status.MALFORMED
                val bytes=ByteArray(size)
                buf.get(bytes)
                val phrase=Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
                    .trim().lowercase(Locale.ROOT)
                if(phrase.isBlank() || phrase.any(Char::isISOControl))
                    return Status.MALFORMED
                if(target.contains(phrase))overlap=true
            }
            if(buf.hasRemaining())Status.MALFORMED
            else if(overlap)Status.POSSIBLE_OVERLAP else Status.NO_OVERLAP
        } catch(_:Exception) { Status.MALFORMED }
    }
}
