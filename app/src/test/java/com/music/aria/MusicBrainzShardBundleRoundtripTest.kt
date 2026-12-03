package com.music.aria

import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Properties

/**
 * Dedicated CI only. Never print raw recordings, artist IDs, payloads or hashes.
 * Bundle and signing key are ephemeral, not packaged as Android resources.
 */
class MusicBrainzShardBundleRoundtripTest {
    private fun bounded(path: Path, max: Int): ByteArray {
        val size=Files.size(path)
        require(size in 1..max.toLong()) { "invalid proof file size" }
        return Files.readAllBytes(path).also { require(it.size.toLong()==size) }
    }

    @Test fun everySignedBundleEntryMatchesProducerAggregate() {
        val location=System.getenv("ARIA_MB_SHARD_BUNDLE_DIR")
        assumeTrue(!location.isNullOrBlank())
        val directory=Path.of(requireNotNull(location))
        val expected=Properties().apply {
            Files.newInputStream(directory.resolve("expected.properties")).use { load(it) }
        }
        fun number(name:String)=requireNotNull(expected.getProperty(name)).toInt()
        val snapshot=requireNotNull(expected.getProperty("snapshot")).toLong()
        val count=number("entries")
        val requiredCount=requireNotNull(System.getenv("ARIA_MB_SHARD_BUNDLE_COUNT")).toInt()
        assertEquals(requiredCount,count)
        val now=snapshot+60 // fixed snapshot consistency, not a runtime freshness claim
        val manifest=bounded(directory.resolve("manifest.bin"),MusicBrainzCompactManifestVerifier.MAX_BYTES)
        val signature=bounded(directory.resolve("signature.der"),80)
        val publicKey=KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(bounded(directory.resolve("public.der"),1024)),
        )
        val storage=Files.createTempDirectory(directory,"floor-")
        try {
            val store=MusicBrainzManifestFloorStore(storage,publicKey)
            val admitted=store.admit(manifest,signature,now,3600,true){true}
            assertTrue("manifest admission failed",admitted is MusicBrainzManifestRead.Available)
            val verified=(admitted as MusicBrainzManifestRead.Available).manifest
            assertEquals(count,verified.entries.size)
            var total=0
            verified.entries.forEachIndexed { index, entry ->
                val d=entry.descriptor
                val prefix="entry.$index."
                val bytes=bounded(directory.resolve("shard-$index.bin"),MusicBrainzCompactShardReader.MAX_BYTES)
                assertEquals(number(prefix+"bytes"),bytes.size)
                assertEquals(12,d.target)
                val read=store.readShard(verified,d.genreMbid,d.exactTag,d.target,bytes,now,3600){true}
                assertTrue("signed shard rejected at position $index",read is MusicBrainzCompactShardRead.Available)
                val shard=(read as MusicBrainzCompactShardRead.Available).shard
                assertEquals(number(prefix+"eligible"),shard.eligibleAssociations)
                assertEquals(number(prefix+"rows"),shard.candidates.size)
                assertEquals(number(prefix+"cutoff"),shard.cutoffVotes ?: 0)
                assertEquals(number(prefix+"above"),shard.strictlyAboveCutoff)
                assertEquals(number(prefix+"tied"),shard.tiedAtCutoff)
                total+=shard.candidates.size
            }
            assertTrue(store.isCurrent(verified.floor))
            println("MB_ROUNDTRIP_READER entries=$count rows=$total")
        } finally {
            storage.toFile().deleteRecursively()
        }
    }
}
