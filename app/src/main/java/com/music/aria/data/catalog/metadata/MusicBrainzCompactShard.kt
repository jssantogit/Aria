package com.music.aria.data.catalog.metadata

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID

/**
 * Research-only format. The independently authenticated manifest must supply
 * this descriptor. A SHA-256 digest detects corruption; it is NOT a signature
 * and cannot authenticate an untrusted manifest.
 */
internal data class MusicBrainzCompactShardDescriptor(
    val genreMbid: UUID,
    val exactTag: String,
    val snapshotEpochSeconds: Long,
    val target: Int,
    val sha256: String,
)

/** Candidate evidence only: never a playable song or a metadata/cover grant. */
internal data class MusicBrainzCompactCandidate(
    val recordingMbid: UUID,
    val netVotes: Int,
    val orderedArtistMbids: List<UUID>,
)

internal data class MusicBrainzCompactShard(
    val descriptor: MusicBrainzCompactShardDescriptor,
    val eligibleAssociations: Int,
    val cutoffVotes: Int?,
    val strictlyAboveCutoff: Int,
    val tiedAtCutoff: Int,
    val candidates: List<MusicBrainzCompactCandidate>,
) {
    val underfilled: Boolean get() = candidates.size < descriptor.target
}

internal enum class MusicBrainzCompactShardRejection {
    NOT_AUTHORIZED, STALE_OR_FUTURE, INVALID_DESCRIPTOR, SIZE_LIMIT,
    DIGEST_MISMATCH, SCOPE_MISMATCH, INVALID_FORMAT,
}

internal sealed interface MusicBrainzCompactShardRead {
    data class Available(val shard: MusicBrainzCompactShard) : MusicBrainzCompactShardRead
    data class Rejected(val reason: MusicBrainzCompactShardRejection) : MusicBrainzCompactShardRead
}

/**
 * Unwired research parser. Input is already bounded by the caller (this
 * second check prevents parsing oversized buffers). No persistence, network,
 * policy mutation, playback, or automatic trust of a local file.
 */
internal object MusicBrainzCompactShardReader {
    private val magic = "ARIAMBTG".toByteArray(Charsets.US_ASCII)
    private val shaPattern = Regex("[0-9a-f]{64}")
    private val targets = setOf(12, 24, 48, 96)
    private val nilUuid = UUID(0L, 0L)
    // Same bounded v1 wire ceiling as the Python exporter. Byte and credit caps remain unchanged.
    const val MAX_ROWS = 2304
    const val MAX_CREDIT_ARTISTS = 64
    const val MAX_BYTES = 1_200_000
    private const val MAX_TAG_BYTES = 256

    fun read(
        bytes: ByteArray,
        descriptor: MusicBrainzCompactShardDescriptor,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        isAuthorized: () -> Boolean,
    ): MusicBrainzCompactShardRead {
        fun rejected(reason: MusicBrainzCompactShardRejection) =
            MusicBrainzCompactShardRead.Rejected(reason)
        if (!isAuthorized()) return rejected(MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
        if (descriptor.genreMbid == nilUuid || descriptor.target !in targets ||
            descriptor.exactTag.isBlank() || descriptor.exactTag != descriptor.exactTag.trim() ||
            descriptor.exactTag.any { it.isISOControl() } ||
            descriptor.exactTag.toByteArray(Charsets.UTF_8).size > MAX_TAG_BYTES ||
            !shaPattern.matches(descriptor.sha256) || descriptor.snapshotEpochSeconds < 0L ||
            nowEpochSeconds < 0L || maxAgeSeconds < 0L
        ) return rejected(MusicBrainzCompactShardRejection.INVALID_DESCRIPTOR)
        if (descriptor.snapshotEpochSeconds > nowEpochSeconds ||
            nowEpochSeconds - descriptor.snapshotEpochSeconds > maxAgeSeconds
        ) return rejected(MusicBrainzCompactShardRejection.STALE_OR_FUTURE)
        if (bytes.isEmpty() || bytes.size > MAX_BYTES)
            return rejected(MusicBrainzCompactShardRejection.SIZE_LIMIT)

        // Snapshot the caller buffer so a concurrent mutation cannot make us
        // parse a different payload from the one whose digest we checked.
        val payload = bytes.copyOf()
        val expectedDigest = ByteArray(32) { i ->
            descriptor.sha256.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(payload), expectedDigest))
            return rejected(MusicBrainzCompactShardRejection.DIGEST_MISMATCH)
        val parsed = try {
            parse(payload, descriptor)
        } catch (_: IOException) {
            return rejected(MusicBrainzCompactShardRejection.INVALID_FORMAT)
        } catch (_: IllegalArgumentException) {
            return rejected(MusicBrainzCompactShardRejection.INVALID_FORMAT)
        }
        if (!isAuthorized()) return rejected(MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
        return parsed
    }

    private fun parse(
        payload: ByteArray,
        descriptor: MusicBrainzCompactShardDescriptor,
    ): MusicBrainzCompactShardRead {
        val source = ByteArrayInputStream(payload)
        val input = DataInputStream(source)
        val header = ByteArray(magic.size).also { input.readFully(it) }
        require(header.contentEquals(magic) && input.readUnsignedShort() == 1)
        val snapshot = input.readLong()
        val genre = input.readMbid()
        val tagLength = input.readUnsignedShort()
        require(tagLength in 1..MAX_TAG_BYTES)
        val tagBytes = ByteArray(tagLength).also { input.readFully(it) }
        val tag = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(tagBytes)).toString()
        val target = input.readUnsignedShort()
        if (snapshot != descriptor.snapshotEpochSeconds || genre != descriptor.genreMbid ||
            tag != descriptor.exactTag || target != descriptor.target
        ) return MusicBrainzCompactShardRead.Rejected(MusicBrainzCompactShardRejection.SCOPE_MISMATCH)

        val eligible = input.readInt()
        val cutoff = input.readInt()
        val above = input.readUnsignedShort()
        val tied = input.readUnsignedShort()
        val count = input.readUnsignedShort()
        require(count <= MAX_ROWS && eligible >= count)
        if (count < target) {
            // Entire eligible set is included; a sparse genre is not a
            // negative proof about other providers or an absent recording.
            require(eligible == count && cutoff == 0 && above == 0 && tied == 0)
        } else {
            // The exporter attests this includes the whole cutoff tier.
            // Internal consistency cannot prove global completeness on its own.
            require(cutoff > 0 && above < target && tied > 0 &&
                above + tied == count && count >= target)
        }
        val rows = ArrayList<MusicBrainzCompactCandidate>(count)
        val seen = HashSet<UUID>()
        var previousVotes = Int.MAX_VALUE
        var previousId = ""
        var actualAbove = 0
        var actualTied = 0
        repeat(count) {
            val recording = input.readMbid()
            val votes = input.readInt()
            val creditCount = input.readUnsignedShort()
            require(creditCount in 1..MAX_CREDIT_ARTISTS)
            val credit = List(creditCount) { input.readMbid() }
            val id = recording.toString()
            require(votes > 0 && votes <= previousVotes && seen.add(recording))
            if (votes == previousVotes) require(id > previousId)
            if (count >= target) {
                require(votes >= cutoff)
                if (votes > cutoff) actualAbove++ else actualTied++
            }
            previousVotes = votes
            previousId = id
            rows += MusicBrainzCompactCandidate(recording, votes, credit)
        }
        require(source.available() == 0)
        if (count >= target) require(actualAbove == above && actualTied == tied)
        return MusicBrainzCompactShardRead.Available(
            MusicBrainzCompactShard(descriptor, eligible, cutoff.takeIf { count >= target },
                above, tied, rows.toList()),
        )
    }

    private fun DataInputStream.readMbid(): UUID =
        UUID(readLong(), readLong()).also { require(it != nilUuid) }
}
