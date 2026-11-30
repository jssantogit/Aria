package com.music.aria.acquisition.a0

import java.io.File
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

    fun verify(receipt:A0VerifiedByteStager.Receipt,privateDirectory:File,
        cancelled:()->Boolean={false}):Status {
        fun stopped()=cancelled() || Thread.currentThread().isInterrupted
        if(stopped())return Status.CANCELLED
        if(receipt.byteCount !in 44L..A0ObservedTransferLimits.MAX_AUDIO_BYTES ||
            !receipt.sha256Hex.matches(Regex("[0-9a-fA-F]{64}")))return Status.INVALID_SOURCE
        return try {
            val root=privateDirectory.toPath().toAbsolutePath().normalize()
            val path=receipt.file.toPath().toAbsolutePath().normalize()
            if(path.parent!=root || !path.fileName.toString().matches(
                    Regex("a0-[0-9]+[.](observed|verified)")) ||
                Files.isSymbolicLink(root) || Files.isSymbolicLink(path) ||
                root.toRealPath()!=root || !Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))
                return Status.INVALID_SOURCE
            val before=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            if(!before.isRegularFile)return Status.INVALID_SOURCE
            if(before.size()!=receipt.byteCount)return Status.CHANGED
            val expected=ByteArray(32) { i ->
                receipt.sha256Hex.substring(i*2,i*2+2).toInt(16).toByte()
            }
            val digest=MessageDigest.getInstance("SHA-256")
            val buffer=ByteArray(64*1024)
            var count=0L
            Files.newInputStream(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS).use { input ->
                while(count<receipt.byteCount) {
                    if(stopped())return Status.CANCELLED
                    val n=input.read(buffer,0,minOf(buffer.size.toLong(),receipt.byteCount-count).toInt())
                    if(n<=0)return Status.CHANGED
                    digest.update(buffer,0,n)
                    count+=n
                }
                if(input.read()!=-1)return Status.CHANGED
            }
            if(stopped())return Status.CANCELLED
            val after=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
            if(!after.isRegularFile || after.size()!=before.size() ||
                before.lastModifiedTime()!=after.lastModifiedTime() ||
                before.fileKey()!=after.fileKey() ||
                !MessageDigest.isEqual(expected,digest.digest()))Status.CHANGED
            else Status.MATCH
        } catch(_:Exception) {
            if(stopped())Status.CANCELLED else Status.READ_FAILURE
        }
    }
}
