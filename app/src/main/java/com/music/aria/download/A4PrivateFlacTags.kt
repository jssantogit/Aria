package com.music.aria.download

import com.music.aria.acquisition.a0.A0ObservedTransferLimits
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.Base64

/**
 * Optional lossless bibliographic normalization in private staging.
 * Never edits the received file or a published URI. The original transport
 * digest is checked before returning a separately hashed publication receipt.
 * Only FLAC is supported here; no decoder, encoder, or audio-frame changes.
 * Do not generate embedded identity IDs: those would be circular evidence
 * for the local identity matcher. Existing unrelated comments are preserved.
 */
internal object A4PrivateFlacTags {
    private const val MAX_METADATA = 8 * 1024 * 1024
    private const val MAX_COMMENTS = 8192
    private val magic = byteArrayOf(102,76,97,67)
    private data class Block(val type: Int, val data: ByteArray)
    private class Unsupported : Exception()
    data class Prepared(val file: File, val byteCount: Long, val sha256Hex: String)

    fun prepare(
        source: A0VerifiedByteStager.Receipt,
        extension: String,
        reference: A4CatalogAcquisitionReference,
        artwork: ByteArray? = null,
        artworkMime: String? = null,
        lyrics: LyricsTag.Embeddable? = null,
        isCancelled: () -> Boolean = { false },
    ): Prepared? {
        if (!extension.equals("flac", true)) return null
        val fields = canonicalFields(reference) ?: return null
        if (!source.file.isFile || Files.isSymbolicLink(source.file.toPath()) ||
            source.file.length() != source.byteCount ||
            source.byteCount !in A0ObservedTransferLimits.MIN_AUDIO_BYTES..
                A0ObservedTransferLimits.MAX_AUDIO_BYTES) throw IOException("A4 invalid transport receipt")
        fun checkActive() {
            if (isCancelled() || Thread.currentThread().isInterrupted)
                throw IOException("A4 private tag preparation cancelled")
        }
        val inputHash = MessageDigest.getInstance("SHA-256")
        val outputHash = MessageDigest.getInstance("SHA-256")
        var temporary: File? = null
        var keep = false
        try {
            DataInputStream(DigestInputStream(source.file.inputStream().buffered(),inputHash)).use { input ->
                checkActive()
                if (!ByteArray(4).also(input::readFully).contentEquals(magic)) return null
                val blocks = mutableListOf<Block>()
                var size = 0
                var last = false
                while (!last) {
                    checkActive()
                    if (blocks.size >= 256) throw Unsupported()
                    val head = input.readUnsignedByte()
                    last = head and 128 != 0
                    val type = head and 127
                    val length = (input.readUnsignedByte() shl 16) or
                        (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                    size += length + 4
                    if (size > MAX_METADATA || type >= 7 ||
                        (blocks.isEmpty() && (type != 0 || length != 34)) ||
                        (blocks.isNotEmpty() && type == 0)) throw Unsupported()
                    blocks.add(Block(type,ByteArray(length).also(input::readFully)))
                }
                if (blocks.count { it.type == 4 } > 1) throw Unsupported()
                val index = blocks.indexOfFirst { it.type == 4 }
                val normalized = Block(4, comments(blocks.getOrNull(index)?.data,
                    fieldsWithLyrics(fields,lyrics)))
                if (index >= 0) blocks[index] = normalized else blocks.add(normalized)
                if (artwork != null && artwork.isNotEmpty() && artwork.size <= 2 * 1024 * 1024) {
                    blocks.removeAll { it.type == 6 }
                    blocks.add(Block(6, pictureBlock(artwork, artworkMime)))
                }
                if (blocks.sumOf { it.data.size + 4 } > MAX_METADATA) throw Unsupported()
                val outputFile = File.createTempFile("a0-", ".partial",source.file.parentFile)
                temporary = outputFile
                var audioBytes = 0L
                FileOutputStream(outputFile).use { raw ->
                    val output = DigestOutputStream(raw,outputHash).buffered()
                    output.write(magic)
                    blocks.forEachIndexed { i, block ->
                        checkActive()
                        val n = block.data.size
                        output.write(block.type or if (i == blocks.lastIndex) 128 else 0)
                        output.write(n ushr 16)
                        output.write(n ushr 8)
                        output.write(n)
                        output.write(block.data)
                    }
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        checkActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        audioBytes += n
                        if (audioBytes > source.byteCount) throw IOException("A4 source grew")
                        output.write(buffer,0,n)
                    }
                    output.flush()
                    raw.fd.sync()
                }
                checkActive()
                if (4L + size + audioBytes != source.byteCount ||
                    !inputHash.digest().hex().equals(source.sha256Hex,true))
                    throw IOException("A4 original receipt digest mismatch")
                if (audioBytes == 0L || outputFile.length() > A0ObservedTransferLimits.MAX_AUDIO_BYTES)
                    throw Unsupported()
                keep = true
                return Prepared(outputFile,outputFile.length(),outputHash.digest().hex())
            }
        } catch (_: Unsupported) {
            // An unhandled metadata layout remains byte-for-byte original;
            // A2 still verifies that original receipt before publication.
            return null
        } catch (_: java.io.EOFException) {
            return null
        } finally {
            if (!keep) temporary?.delete()
        }
    }

    private fun canonicalFields(reference: A4CatalogAcquisitionReference): Map<String,List<String>>? {
        val fields = linkedMapOf<String, List<String>>()
        fun add(key: String, values: List<String>) {
            val valid = values.filter {
                it.isNotBlank() && it.length <= 512 && !it.any(Char::isISOControl)
            }.distinct()
            if (valid.isNotEmpty()) fields[key] = valid
        }
        fun add(key: String, value: String?) = add(key, listOfNotNull(value))
        add("TITLE", reference.title)
        add("ARTIST", reference.artist)
        add("ALBUM", reference.album)
        add("ALBUMARTIST", reference.albumArtist)
        add("TRACKNUMBER", reference.track?.takeIf { it > 0 }?.toString())
        add("DISCNUMBER", reference.disc?.takeIf { it > 0 }?.toString())
        add("DATE", reference.releaseDate)
        add("ORIGINALDATE", reference.originalReleaseDate)
        add("GENRE", reference.genres.take(32))
        return fields.takeIf { it.keys.containsAll(listOf("TITLE","ARTIST","ALBUM","ALBUMARTIST")) }
    }

    /** Shared bounded Vorbis comment payload, excluding container-specific prefix/framing. */
    internal fun normalizeCommentBlock(
        existing: ByteArray,
        reference: A4CatalogAcquisitionReference,
        artwork: ByteArray? = null,
        artworkMime: String? = null,
        lyrics: LyricsTag.Embeddable? = null,
    ): ByteArray? {
        val fields=canonicalFields(reference)?.toMutableMap() ?:return null
        fields.putAll(fieldsWithLyrics(emptyMap(),lyrics))
        if (artwork != null && artwork.isNotEmpty() && artwork.size <= 2 * 1024 * 1024) {
            fields["METADATA_BLOCK_PICTURE"] = listOf(
                Base64.getEncoder().encodeToString(pictureBlock(artwork, artworkMime)))
        }
        if(existing.size>MAX_METADATA)return null
        return try { comments(existing,fields) } catch(_:Unsupported) { null }
    }

    private fun fieldsWithLyrics(
        fields:Map<String,List<String>>,
        lyrics:LyricsTag.Embeddable?,
    ):Map<String,List<String>> = fields.toMutableMap().apply {
        lyrics?.plain?.takeIf { it.isNotBlank() && it.length<=64_000 }?.let {
            this["LYRICS"]=listOf(it)
        }
        lyrics?.enhanced?.takeIf { it.isNotBlank() && it.length<=128_000 }?.let {
            this["ARIA_LYRICS"]=listOf(it)
        }
    }

    private fun pictureBlock(image:ByteArray,mime:String?):ByteArray {
        val type=(mime?.takeIf { it in setOf("image/jpeg","image/png") } ?: "image/jpeg")
            .toByteArray(Charsets.US_ASCII)
        val out=ByteArrayOutputStream(image.size+type.size+32)
        fun le(value:Int) { repeat(4) { out.write(value ushr (it*8)) } }
        le(3);le(type.size);out.write(type);le(0)
        le(0);le(0);le(0);le(0)
        le(image.size);out.write(image)
        return out.toByteArray()
    }

    private fun comments(existing: ByteArray?, fields: Map<String,List<String>>): ByteArray {
        val vendor: ByteArray
        val preserved = mutableListOf<ByteArray>()
        if (existing == null) {
            vendor = "Aria".toByteArray(Charsets.UTF_8)
        } else {
            val input = ByteBuffer.wrap(existing).order(ByteOrder.LITTLE_ENDIAN)
            fun integer(): Int {
                if (input.remaining() < 4) throw Unsupported()
                return input.int.takeIf { it >= 0 } ?: throw Unsupported()
            }
            fun bytes(): ByteArray {
                val n = integer()
                if (n > input.remaining()) throw Unsupported()
                return ByteArray(n).also { input.get(it) }
            }
            vendor = bytes()
            val count = integer()
            if (count > MAX_COMMENTS) throw Unsupported()
            repeat(count) {
                val raw = bytes()
                val separator = raw.indexOf(61.toByte())
                if (separator <= 0) throw Unsupported()
                val key = String(raw,0,separator,Charsets.US_ASCII).uppercase(Locale.ROOT)
                val canonical = when (key) {
                    "ALBUM ARTIST", "ALBUM_ARTIST" -> "ALBUMARTIST"
                    else -> key
                }
                if (canonical !in fields) preserved.add(raw)
            }
            if (input.hasRemaining()) throw Unsupported()
        }
        val entries = preserved + fields.flatMap { (key, values) ->
            values.map { (key + "=" + it).toByteArray(Charsets.UTF_8) }
        }
        if (entries.size > MAX_COMMENTS) throw Unsupported()
        val output = ByteArrayOutputStream()
        fun integer(n: Int) {
            repeat(4) { output.write(n ushr (it * 8)) }
        }
        fun bytes(raw: ByteArray) {
            integer(raw.size)
            output.write(raw)
        }
        bytes(vendor)
        integer(entries.size)
        entries.forEach(::bytes)
        return output.toByteArray().also { if (it.size > MAX_METADATA) throw Unsupported() }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}
