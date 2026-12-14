package com.music.aria.data.catalog.metadata

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.BufferUnderflowException

/** Transport only: the caller still verifies the independently pinned manifest and all shard digests. */
internal class MusicBrainzPackedIndex private constructor(
    private val bytes: ByteArray,
    private val slices: Map<String, Pair<Int, Int>>,
) : MusicBrainzIndexPackageSource {
    override fun open(name: String): ByteArrayInputStream? {
        val (offset, size) = slices[name] ?: return null
        return ByteArrayInputStream(bytes, offset, size)
    }

    companion object {
        private const val MAX_PAYLOAD = 32_000_000L
        const val MAX_BYTES = 32_000_000 + MusicBrainzCompactManifestVerifier.MAX_BYTES + 80 + 20 + 4 * MusicBrainzCompactManifestVerifier.MAX_ENTRIES
        private val magic = "ARIAMBPK".toByteArray(Charsets.US_ASCII)
        private val namePattern = Regex("bundle-([1-9][0-9]{0,3})\\.bin")

        fun count(name: String): Int? = namePattern.matchEntire(name)?.groupValues?.get(1)
            ?.toIntOrNull()?.takeIf { it in 1..MusicBrainzCompactManifestVerifier.MAX_ENTRIES }

        fun parse(bytes: ByteArray, expectedCount: Int): MusicBrainzPackedIndex? {
            if (bytes.size !in 20..MAX_BYTES ||
                expectedCount !in 1..MusicBrainzCompactManifestVerifier.MAX_ENTRIES) return null
            return try {
                val buffer = ByteBuffer.wrap(bytes)
                val header = ByteArray(8)
                buffer.get(header)
                if (!header.contentEquals(magic) || buffer.short.toInt() != 1 ||
                    buffer.short.toInt() != expectedCount) return null
                val manifestSize = buffer.int
                val signatureSize = buffer.int
                val slices = linkedMapOf<String, Pair<Int, Int>>()
                fun slice(name: String, size: Int, cap: Int): Boolean {
                    if (size !in 1..cap || size > buffer.remaining()) return false
                    slices[name] = buffer.position() to size
                    buffer.position(buffer.position() + size)
                    return true
                }
                if (!slice("manifest.bin", manifestSize, MusicBrainzCompactManifestVerifier.MAX_BYTES) ||
                    !slice("signature.der", signatureSize, 80)) return null
                var total = 0L
                repeat(expectedCount) { i ->
                    val size = buffer.int
                    if (!slice("shard-$i.bin", size, MusicBrainzCompactShardReader.MAX_BYTES)) return null
                    total += size
                    if (total > MAX_PAYLOAD) return null
                }
                if (buffer.hasRemaining()) null else MusicBrainzPackedIndex(bytes, slices)
            } catch (_: BufferUnderflowException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
