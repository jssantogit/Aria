package com.music.aria.data.catalog.metadata

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.util.Locale
import java.util.UUID

/**
 * Research-only manifest. The pinned key must be supplied by a trusted caller,
 * never read from the downloaded envelope. No real publication key is bundled.
 */
internal data class MusicBrainzManifestFloor(
    val generation: Long,
    val snapshotEpochSeconds: Long,
    val manifestSha256: String,
)

internal data class MusicBrainzManifestEntry(
    val descriptor: MusicBrainzCompactShardDescriptor,
    val sizeBytes: Int,
)

internal data class MusicBrainzVerifiedManifest(
    val floor: MusicBrainzManifestFloor,
    val entries: List<MusicBrainzManifestEntry>,
) {
    fun entry(genre: UUID, exactTag: String, target: Int): MusicBrainzManifestEntry? =
        entries.singleOrNull {
            it.descriptor.genreMbid == genre && it.descriptor.exactTag == exactTag &&
                it.descriptor.target == target
        }
}

internal enum class MusicBrainzManifestRejection {
    NOT_AUTHORIZED, SIZE_LIMIT, INVALID_SIGNATURE, INVALID_FORMAT,
    INVALID_CLOCK_OR_FLOOR, STALE_OR_FUTURE, ROLLBACK_OR_EQUIVOCATION,
}

internal sealed interface MusicBrainzManifestRead {
    data class Available(val manifest: MusicBrainzVerifiedManifest) : MusicBrainzManifestRead
    data class Rejected(val reason: MusicBrainzManifestRejection) : MusicBrainzManifestRead
}

/** Independent of file download, atomic storage and key provisioning. */
internal object MusicBrainzCompactManifestVerifier {
    private val magic = "ARIAMBMF".toByteArray(Charsets.US_ASCII)
    private val shaPattern = Regex("[0-9a-f]{64}")
    private val targets = setOf(12,24,48,96)
    private val nil = UUID(0L,0L)
    const val MAX_ENTRIES = 8192
    const val MAX_BYTES = 4_000_000

    fun verify(
        bytes: ByteArray,
        signature: ByteArray,
        pinnedKey: PublicKey,
        floor: MusicBrainzManifestFloor?,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        isAuthorized: () -> Boolean,
    ): MusicBrainzManifestRead {
        fun reject(reason: MusicBrainzManifestRejection) = MusicBrainzManifestRead.Rejected(reason)
        if (!isAuthorized()) return reject(MusicBrainzManifestRejection.NOT_AUTHORIZED)
        if (bytes.isEmpty() || bytes.size > MAX_BYTES || signature.size !in 8..80)
            return reject(MusicBrainzManifestRejection.SIZE_LIMIT)
        if (nowEpochSeconds < 0L || maxAgeSeconds < 0L ||
            floor?.let { it.generation <= 0L || it.snapshotEpochSeconds < 0L ||
                !shaPattern.matches(it.manifestSha256) } == true)
            return reject(MusicBrainzManifestRejection.INVALID_CLOCK_OR_FLOOR)
        val payload = bytes.copyOf()
        val sig = signature.copyOf()
        val valid = try {
            pinnedKey is ECPublicKey && pinnedKey.params.curve.field.fieldSize == 256 &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(pinnedKey)
                    update(payload)
                    verify(sig)
                }
        } catch (_: GeneralSecurityException) {
            false
        }
        if (!valid) return reject(MusicBrainzManifestRejection.INVALID_SIGNATURE)
        val hash = MessageDigest.getInstance("SHA-256").digest(payload).toHex()
        val manifest = try {
            parse(payload, hash)
        } catch (_: IOException) {
            return reject(MusicBrainzManifestRejection.INVALID_FORMAT)
        } catch (_: IllegalArgumentException) {
            return reject(MusicBrainzManifestRejection.INVALID_FORMAT)
        }
        val next = manifest.floor
        if (next.snapshotEpochSeconds > nowEpochSeconds ||
            nowEpochSeconds-next.snapshotEpochSeconds > maxAgeSeconds)
            return reject(MusicBrainzManifestRejection.STALE_OR_FUTURE)
        if (floor != null &&
            (next.generation < floor.generation || next.snapshotEpochSeconds < floor.snapshotEpochSeconds ||
                (next.generation == floor.generation &&
                    (next.manifestSha256 != floor.manifestSha256 ||
                        next.snapshotEpochSeconds != floor.snapshotEpochSeconds))))
            return reject(MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
        if (!isAuthorized()) return reject(MusicBrainzManifestRejection.NOT_AUTHORIZED)
        return MusicBrainzManifestRead.Available(manifest)
    }

    /** Use only an entry from the verified, correctly scoped manifest. */
    fun readShard(
        manifest: MusicBrainzVerifiedManifest,
        genre: UUID,
        exactTag: String,
        target: Int,
        bytes: ByteArray,
        nowEpochSeconds: Long,
        maxAgeSeconds: Long,
        isAuthorized: () -> Boolean,
    ): MusicBrainzCompactShardRead {
        if (!isAuthorized()) return MusicBrainzCompactShardRead.Rejected(
            MusicBrainzCompactShardRejection.NOT_AUTHORIZED,
        )
        val entry = manifest.entry(genre,exactTag,target)
            ?: return MusicBrainzCompactShardRead.Rejected(MusicBrainzCompactShardRejection.SCOPE_MISMATCH)
        if (bytes.size != entry.sizeBytes) return MusicBrainzCompactShardRead.Rejected(
            MusicBrainzCompactShardRejection.SIZE_LIMIT,
        )
        return MusicBrainzCompactShardReader.read(bytes,entry.descriptor,nowEpochSeconds,maxAgeSeconds,isAuthorized)
    }

    private fun parse(bytes: ByteArray, hash: String): MusicBrainzVerifiedManifest {
        val source=ByteArrayInputStream(bytes)
        val input=DataInputStream(source)
        val header=ByteArray(8).also { input.readFully(it) }
        require(header.contentEquals(magic) && input.readUnsignedShort()==1)
        val generation=input.readLong()
        val snapshot=input.readLong()
        require(generation>0L && snapshot>=0L)
        val count=input.readUnsignedShort()
        require(count in 1..MAX_ENTRIES)
        val entries=ArrayList<MusicBrainzManifestEntry>(count)
        val namesByGenre=mutableMapOf<UUID,String>()
        val genresByName=mutableMapOf<String,UUID>()
        var previousId=""
        var previousTarget=0
        repeat(count) {
            val id=UUID(input.readLong(),input.readLong())
            require(id!=nil)
            val length=input.readUnsignedShort()
            require(length in 1..256)
            val raw=ByteArray(length).also { input.readFully(it) }
            val tag=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
            require(tag.isNotBlank() && tag==tag.trim().lowercase(Locale.ROOT) && tag.none { it.isISOControl() })
            val target=input.readUnsignedShort()
            val size=input.readInt()
            require(target in targets && size in 1..MusicBrainzCompactShardReader.MAX_BYTES)
            val digest=ByteArray(32).also { input.readFully(it) }.toHex()
            val key=id.toString()
            require(key>previousId || (key==previousId && target>previousTarget))
            require(namesByGenre.putIfAbsent(id,tag).let { it==null || it==tag })
            require(genresByName.putIfAbsent(tag,id).let { it==null || it==id })
            previousId=key
            previousTarget=target
            entries+=MusicBrainzManifestEntry(
                MusicBrainzCompactShardDescriptor(id,tag,snapshot,target,digest),size,
            )
        }
        require(source.available()==0)
        return MusicBrainzVerifiedManifest(MusicBrainzManifestFloor(generation,snapshot,hash),entries.toList())
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
}
