package com.music.aria

import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** All IDs, votes and snapshots in this fixture are invented. */
class MusicBrainzCompactShardContractTest {
    private fun id(n: Long) = UUID(0x4000L, Long.MIN_VALUE + n)
    private val genre = id(900)
    private val tag = "synthetic genre"
    private val snapshot = 1_800_000_000L
    private val now = snapshot + 60
    private val age = 3600L
    private data class Row(val id: UUID, val votes: Int, val artists: List<UUID>)
    private fun candidates() = (1L..15L).map { n ->
        Row(id(n), if (n <= 5) 4 else 3, listOf(id(100+n), id(201)))
    }
    private fun bytes(
        rows: List<Row> = candidates(),
        eligible: Int = 120,
        cutoff: Int = 3,
        above: Int = 5,
        tied: Int = 10,
        scope: UUID = genre,
        tagName: String = tag,
        time: Long = snapshot,
        target: Int = 12,
        version: Int = 1,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { out ->
            fun writeId(id: UUID) {
                out.writeLong(id.mostSignificantBits)
                out.writeLong(id.leastSignificantBits)
            }
            out.write("ARIAMBTG".toByteArray(Charsets.US_ASCII))
            out.writeShort(version)
            out.writeLong(time)
            writeId(scope)
            val name = tagName.toByteArray(Charsets.UTF_8)
            out.writeShort(name.size)
            out.write(name)
            out.writeShort(target)
            out.writeInt(eligible)
            out.writeInt(cutoff)
            out.writeShort(above)
            out.writeShort(tied)
            out.writeShort(rows.size)
            rows.forEach { row ->
                writeId(row.id)
                out.writeInt(row.votes)
                out.writeShort(row.artists.size)
                row.artists.forEach { writeId(it) }
            }
        }
        return output.toByteArray()
    }
    private fun descriptor(data: ByteArray) = MusicBrainzCompactShardDescriptor(
        genre, tag, snapshot, 12, MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) },
    )
    private fun read(data: ByteArray, d: MusicBrainzCompactShardDescriptor = descriptor(data),
                     clock: Long = now, authorized: () -> Boolean = { true }) =
        MusicBrainzCompactShardReader.read(data, d, clock, age, authorized)
    private fun rejected(result: MusicBrainzCompactShardRead, reason: MusicBrainzCompactShardRejection) =
        assertEquals(MusicBrainzCompactShardRead.Rejected(reason), result)

    @Test fun pythonReferenceEncoderAndKotlinReaderAgreeOnFixedBinaryFixture() {
        val properties = java.util.Properties()
        requireNotNull(javaClass.getResourceAsStream("/musicbrainz-compact-shard-synthetic.properties"))
            .use { properties.load(it) }
        val payload = java.util.Base64.getDecoder().decode(properties.getProperty("payload_base64"))
        val descriptor = MusicBrainzCompactShardDescriptor(
            UUID.fromString(properties.getProperty("genre_mbid")),
            properties.getProperty("exact_tag"),
            properties.getProperty("snapshot").toLong(),
            properties.getProperty("target").toInt(),
            properties.getProperty("sha256"),
        )
        assertEquals(877, payload.size)
        assertArrayEquals(bytes(), payload)
        val result = (read(payload, descriptor) as MusicBrainzCompactShardRead.Available).shard
        assertEquals(120, result.eligibleAssociations)
        assertEquals(15, result.candidates.size)
        assertEquals(listOf(id(101), id(201)), result.candidates.first().orderedArtistMbids)
    }

    @Test fun completeTierAndOrderedCreditsArePreserved() {
        val result = (read(bytes()) as MusicBrainzCompactShardRead.Available).shard
        assertEquals(15, result.candidates.size)
        assertEquals(120, result.eligibleAssociations)
        assertEquals(3, result.cutoffVotes)
        assertEquals(5, result.strictlyAboveCutoff)
        assertEquals(10, result.tiedAtCutoff)
        assertEquals(listOf(id(101), id(201)), result.candidates.first().orderedArtistMbids)
        assertFalse(result.underfilled)
    }

    @Test fun sparseGenreCanContainEveryEligibleCandidateWithoutInventingCutoff() {
        val result = (read(bytes(candidates().take(2), 2, 0, 0, 0)) as
            MusicBrainzCompactShardRead.Available).shard
        assertTrue(result.underfilled)
        assertNull(result.cutoffVotes)
        assertEquals(2, result.candidates.size)
        val empty = (read(bytes(emptyList(),0,0,0,0)) as MusicBrainzCompactShardRead.Available).shard
        assertTrue(empty.underfilled)
        assertTrue(empty.candidates.isEmpty())
        rejected(read(bytes(candidates().take(2), 3, 0, 0, 0)),
            MusicBrainzCompactShardRejection.INVALID_FORMAT)
    }

    @Test fun incompleteTiesAndInvalidVoteOrderAreRejectedEvenWithMatchingDigest() {
        rejected(read(bytes(candidates().take(12))), MusicBrainzCompactShardRejection.INVALID_FORMAT)
        rejected(read(bytes(candidates().reversed())), MusicBrainzCompactShardRejection.INVALID_FORMAT)
        rejected(read(bytes(candidates(), cutoff=2)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
        rejected(read(bytes(candidates(), above=4, tied=11)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
    }

    @Test fun repeatedRecordingMissingCreditAndNonPositiveVotesAreRejected() {
        val rows = candidates()
        for (bad in listOf(
            rows.dropLast(1) + rows[0],
            rows.dropLast(1) + rows.last().copy(artists=emptyList()),
            rows.dropLast(1) + rows.last().copy(votes=0),
            rows.dropLast(1) + rows.last().copy(id=UUID(0L,0L)),
            rows.dropLast(1) + rows.last().copy(artists=listOf(UUID(0L,0L))),
            rows.dropLast(1) + rows.last().copy(artists=List(65) { id(1000L+it) }),
        )) rejected(read(bytes(bad)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
    }

    @Test fun exactScopeSnapshotAndTargetMustMatchAuthenticatedDescriptor() {
        for (wrong in listOf(bytes(scope=id(901)),bytes(tagName="Synthetic Genre"),
            bytes(time=snapshot+1),bytes(target=24)))
            rejected(read(wrong), MusicBrainzCompactShardRejection.SCOPE_MISMATCH)
        rejected(read(bytes(version=2)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
    }

    @Test fun corruptionTrailingBytesAndTruncationFailClosed() {
        val data = bytes()
        val bad = data.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        rejected(read(bad, descriptor(data)), MusicBrainzCompactShardRejection.DIGEST_MISMATCH)
        rejected(read(data+byteArrayOf(0)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
        rejected(read(data.copyOf(data.size-1)), MusicBrainzCompactShardRejection.INVALID_FORMAT)
        rejected(read(ByteArray(MusicBrainzCompactShardReader.MAX_BYTES+1)),
            MusicBrainzCompactShardRejection.SIZE_LIMIT)
    }

    @Test fun disabledRevokedExpiredAndFutureDataNeverReachConsumer() {
        val data = bytes()
        rejected(read(data, authorized={ false }), MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
        var checks = 0
        rejected(read(data, authorized={ ++checks == 1 }), MusicBrainzCompactShardRejection.NOT_AUTHORIZED)
        assertEquals(2, checks)
        rejected(read(data, clock=snapshot+age+1), MusicBrainzCompactShardRejection.STALE_OR_FUTURE)
        rejected(read(data, clock=snapshot-1), MusicBrainzCompactShardRejection.STALE_OR_FUTURE)
        assertTrue(read(data, clock=snapshot+age) is MusicBrainzCompactShardRead.Available)
    }

    @Test fun digestAndPolicyDescriptorAreValidatedBeforeParsing() {
        val data=bytes()
        rejected(read(data, descriptor(data).copy(sha256="bad")), MusicBrainzCompactShardRejection.INVALID_DESCRIPTOR)
        rejected(read(data, descriptor(data).copy(target=13)), MusicBrainzCompactShardRejection.INVALID_DESCRIPTOR)
        rejected(read(data, descriptor(data).copy(exactTag=" ")), MusicBrainzCompactShardRejection.INVALID_DESCRIPTOR)
    }
}
