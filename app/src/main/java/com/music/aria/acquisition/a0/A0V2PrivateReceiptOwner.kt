package com.music.aria.acquisition.a0

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Local shadow fixture ownership. Each owner creates a NEW private child;
 * never adopts a caller-supplied receipt or an existing scratch directory.
 * Only cooperating users of this API are excluded; not an OS security
 * boundary against other writers with the same UID. No network/publication.
 */
internal class A0V2PrivateReceiptOwner private constructor(
    private val root:Path,private val rootKey:Any
) {
    enum class State { EMPTY, STAGING, SEALED, LEASED, RETIRED, DISCARDED, FAILED }
    enum class Cleanup { BUSY, DISCARDED, FAILED }
    private var state=State.EMPTY
    private var receipt:A0VerifiedByteStager.Receipt?=null
    private var receiptKey:Any?=null
    private var active:Lease?=null
    val status:State get()=synchronized(this) { state }

    class Lease internal constructor(
        private val owner:A0V2PrivateReceiptOwner,
        internal val receipt:A0VerifiedByteStager.Receipt,
        internal val directory:File
    ) : AutoCloseable {
        // A work pin survives close() until the actual worker returns.
        // All counters are guarded by the owner's monitor.
        private var pins=0
        private var closing=false
        internal val isOpen:Boolean get()=synchronized(owner) {
            owner.active===this && !closing && owner.sameRoot() && owner.sameReceipt()
        }
        internal fun pin():AutoCloseable? = synchronized(owner) {
            if(owner.active!==this || closing || pins!=0 || !owner.sameRoot() || !owner.sameReceipt())return@synchronized null
            pins++
            object:AutoCloseable {
                private var released=false
                override fun close()=synchronized(owner) {
                    if(!released) {
                        released=true
                        pins--
                        if(closing && pins==0)owner.release(this@Lease)
                    }
                }
            }
        }
        override fun close()=synchronized(owner) {
            closing=true
            if(pins==0)owner.release(this)
        }
        override fun toString()="LocalReceiptLease(redacted)"
    }

    private fun sameRoot():Boolean = try {
        val attrs=Files.readAttributes(root,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
        attrs.isDirectory && attrs.fileKey()==rootKey && root.toRealPath()==root
    } catch(_:Exception) { false }

    private fun fileKey(sealed:A0VerifiedByteStager.Receipt):Any? = try {
        val path=sealed.file.toPath()
        val attrs=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
        if(path.parent==root && attrs.isRegularFile)attrs.fileKey() else null
    } catch(_:Exception) { null }

    private fun sameReceipt():Boolean {
        val sealed=receipt ?:return false
        val key=receiptKey ?:return false
        return fileKey(sealed)==key
    }

    /** Stage only generated/authorized local bytes. Caller owns the stream. */
    fun stage(source:InputStream,byteCount:Long,cancelled:()->Boolean={false}):Boolean {
        synchronized(this) {
            if(state!=State.EMPTY)return false
            if(!sameRoot()) { state=State.FAILED;return false }
            state=State.STAGING
        }
        val staged=try {
            A0VerifiedByteStager.stageObserved(source,root.toFile(),byteCount,cancelled)
        } catch(_:Exception) { null }
        return synchronized(this) {
            receipt=staged
            receiptKey=if(staged!=null && sameRoot())fileKey(staged) else null
            state=if(staged!=null && receiptKey!=null)State.SEALED else State.FAILED
            state==State.SEALED
        }
    }

    /** Exactly one lease lifetime per receipt. A new attempt requires a new owner. */
    @Synchronized fun acquire():Lease? {
        if(state!=State.SEALED)return null
        val sealed=receipt ?:return null
        if(!sameRoot() || !sameReceipt()) { state=State.FAILED;return null }
        return Lease(this,sealed,root.toFile()).also { active=it;state=State.LEASED }
    }

    @Synchronized private fun release(lease:Lease) {
        if(active!==lease || state!=State.LEASED)return
        active=null
        state=if(sameRoot() && sameReceipt())State.RETIRED else State.FAILED
    }

    /**
     * No recursive deletion: unknown files, replaced directories and symlinks
     * are left alone. A caller must retain the lease until native work drains.
     */
    @Synchronized fun discard():Cleanup {
        if(state==State.STAGING || state==State.LEASED)return Cleanup.BUSY
        if(state==State.DISCARDED)return Cleanup.DISCARDED
        if(!sameRoot()) { state=State.FAILED;return Cleanup.FAILED }
        return try {
            val expected=receipt?.file?.toPath()
            val children=Files.newDirectoryStream(root).use { stream ->
                val entries=stream.iterator()
                val first=if(entries.hasNext())entries.next() else null
                if(entries.hasNext())throw IOException("Unexpected local fixture entry")
                listOfNotNull(first)
            }
            if(children.any { it!=expected || !Files.isRegularFile(it,LinkOption.NOFOLLOW_LINKS) })
                throw IOException("Unexpected local fixture entry")
            if(expected!=null && children.contains(expected)) {
                if(!sameReceipt() || !sameRoot())throw IOException("Replaced local fixture")
                Files.delete(expected)
            }
            if(!sameRoot())throw IOException("Replaced fixture directory")
            Files.delete(root)
            receipt=null
            receiptKey=null
            state=State.DISCARDED
            Cleanup.DISCARDED
        } catch(_:Exception) {
            state=State.FAILED
            Cleanup.FAILED
        }
    }

    companion object {
        /** Caller supplies the canonical app-private cache, not a public path. */
        fun create(privateCache:File):A0V2PrivateReceiptOwner? = try {
            val parent=privateCache.toPath().toAbsolutePath()
            if(parent!=parent.normalize() || parent.toRealPath()!=parent ||
                !Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS))null
            else {
                val root=Files.createTempDirectory(parent,"aria-v2-owned-")
                val key=Files.readAttributes(root,BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS).fileKey()
                // Unsupported filesystem identity: fail closed before staging.
                if(key==null) { Files.delete(root);null }
                else A0V2PrivateReceiptOwner(root,key)
            }
        } catch(_:Exception) { null }
    }
}
