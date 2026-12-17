package com.music.aria.acquisition.a0

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Local integrity check, not source authenticity. The expected digest is
 * the observed receipt from staging, not a trusted recording fingerprint.
 * The caller must own a private staging directory and exclude concurrent
 * writers. Two checks do not make path-based media readers atomic.
 */
internal object A0V2ReceiptIntegrity {
    enum class Status { MATCH, INVALID_SOURCE, CHANGED, CANCELLED, READ_FAILURE }
    enum class Detail { CANCELLED, INVALID_RECEIPT, INVALID_PATH, INVALID_FILE_TYPE,
        SIZE, DIGEST, ATTRIBUTES, OPEN_OR_READ, UNSUPPORTED_OPTION, MATCH }
    data class Check(val status:Status,val detail:Detail)

    fun verify(receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Status =
        inspect(receipt,privateDirectory,cancelled).status

    fun inspect(receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Check {
        fun stopped()=cancelled() || Thread.currentThread().isInterrupted
        fun stop()=Check(Status.CANCELLED,Detail.CANCELLED)
        if(stopped())return stop()
        if(receipt.byteCount !in 44L..A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
            !receipt.sha256Hex.matches(Regex("[0-9a-fA-F]{64}")))
            return Check(Status.INVALID_SOURCE,Detail.INVALID_RECEIPT)
        return try {
            // Native media readers receive the original File path. Never
            // hash a lexically normalized substitute: a symlink followed by
            // ".." can resolve to a different file in the filesystem.
            val root=privateDirectory.toPath().toAbsolutePath()
            val path=receipt.file.toPath().toAbsolutePath()
            if(root!=root.normalize() || path!=path.normalize())
                return Check(Status.INVALID_SOURCE,Detail.INVALID_PATH)
            val name=path.fileName?.toString()
                ?:return Check(Status.INVALID_SOURCE,Detail.INVALID_PATH)
            // File.createTempFile does not promise a numeric-only random suffix.
            // Ownership, direct-child containment and the digest are the guards.
            if(path.parent!=root || name.length !in 12..255 ||
                !name.startsWith("a0-") ||
                !(name.endsWith(".observed") || name.endsWith(".verified")) ||
                name.any(Char::isISOControl) ||
                Files.isSymbolicLink(root) || Files.isSymbolicLink(path) ||
                root.toRealPath()!=root || !Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))
                return Check(Status.INVALID_SOURCE,Detail.INVALID_PATH)
            val before=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            if(!before.isRegularFile)return Check(Status.INVALID_SOURCE,Detail.INVALID_FILE_TYPE)
            if(before.size()!=receipt.byteCount)return Check(Status.CHANGED,Detail.SIZE)
            val expected=ByteArray(32) { i ->
                receipt.sha256Hex.substring(i*2,i*2+2).toInt(16).toByte()
            }
            val digest=MessageDigest.getInstance("SHA-256")
            val buffer=ByteBuffer.allocate(64*1024)
            var count=0L
            // Use the channel API directly, retaining NOFOLLOW_LINKS.
            // No fallback to a link-following open on unsupported runtimes.
            Files.newByteChannel(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use { channel ->
                while(count<receipt.byteCount) {
                    if(stopped())return stop()
                    buffer.clear()
                    buffer.limit(minOf(buffer.capacity().toLong(),receipt.byteCount-count).toInt())
                    val n=channel.read(buffer)
                    if(n<=0)return Check(Status.CHANGED,Detail.SIZE)
                    digest.update(buffer.array(),0,n)
                    count+=n
                }
                buffer.clear()
                buffer.limit(1)
                if(channel.read(buffer)!=-1)return Check(Status.CHANGED,Detail.SIZE)
            }
            if(stopped())return stop()
            val after=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            if(!after.isRegularFile || after.size()!=before.size() ||
                before.lastModifiedTime()!=after.lastModifiedTime() ||
                before.fileKey()!=after.fileKey())Check(Status.CHANGED,Detail.ATTRIBUTES)
            else if(!MessageDigest.isEqual(expected,digest.digest()))Check(Status.CHANGED,Detail.DIGEST)
            else Check(Status.MATCH,Detail.MATCH)
        } catch(_:UnsupportedOperationException) {
            if(stopped())stop() else Check(Status.READ_FAILURE,Detail.UNSUPPORTED_OPTION)
        } catch(_:Exception) {
            if(stopped())stop() else Check(Status.READ_FAILURE,Detail.OPEN_OR_READ)
        }
    }
}
