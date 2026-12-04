package com.music.aria.acquisition.offline

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Installed test-only DocumentsProvider. renameDocument deliberately replaces
 * the document ID, matching providers that return a different URI after rename.
 * No production provider or user storage is touched.
 */
class A2FixtureDocumentsProvider:DocumentsProvider() {
    private data class Doc(
        val id:String,val name:String,val mime:String,val file:File,
    )

    override fun onCreate():Boolean = true

    /**
     * Grant tree access from the provider's own UID. The instrumentation target
     * cannot grant a URI owned by this separate test APK directly.
     */
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle? {
        if(method!="grantTree") return super.call(method,arg,extras)
        val target=extras?.getString("targetPackage")
            ?: throw IllegalArgumentException("targetPackage is required")
        val tree=DocumentsContract.buildTreeDocumentUri(AUTHORITY,"root")
        requireNotNull(context).grantUriPermission(
            target,
            tree,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        return Bundle().apply { putBoolean("granted",true) }
    }

    override fun queryRoots(projection:Array<out String>?):Cursor {
        val columns=projection ?: arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
        )
        return cursor(columns,mapOf(
            DocumentsContract.Root.COLUMN_ROOT_ID to "root",
            DocumentsContract.Root.COLUMN_FLAGS to DocumentsContract.Root.FLAG_SUPPORTS_CREATE,
            DocumentsContract.Root.COLUMN_TITLE to "Aria SAF fixture",
            DocumentsContract.Root.COLUMN_DOCUMENT_ID to "root",
            DocumentsContract.Root.COLUMN_MIME_TYPES to "*/*",
        ))
    }

    override fun queryDocument(documentId:String,projection:Array<out String>?):Cursor {
        val doc=docs[documentId] ?: throw FileNotFoundException(documentId)
        val columns=projection ?: arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
        )
        return cursor(columns,docValues(doc))
    }

    override fun queryChildDocuments(
        parentDocumentId:String,projection:Array<out String>?,sortOrder:String?,
    ):Cursor {
        if(parentDocumentId!="root")throw FileNotFoundException(parentDocumentId)
        val columns=projection ?: arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS,
        )
        val result=MatrixCursor(columns)
        docs.values.forEach { doc ->
            val values=docValues(doc)
            result.addRow(columns.map { values[it] ?: 0 }.toTypedArray())
        }
        return result
    }

    override fun createDocument(
        parentDocumentId:String,mimeType:String,displayName:String,
    ):String {
        if(parentDocumentId!="root")throw FileNotFoundException(parentDocumentId)
        val id=synchronized(stateLock) { "temp-${++createCount}" }
        val fixtureDir=File(requireNotNull(context).filesDir,"aria-saf-fixture")
        if(!fixtureDir.isDirectory && !fixtureDir.mkdirs())
            throw FileNotFoundException("fixture directory unavailable")
        val file=File(fixtureDir,"aria-saf-${id}.bin")
        if(!file.createNewFile())throw FileNotFoundException("fixture file collision")
        docs[id]=Doc(id,displayName,mimeType,file)
        return id
    }

    override fun renameDocument(documentId:String,displayName:String):String {
        val old=docs.remove(documentId) ?: throw FileNotFoundException(documentId)
        val id=synchronized(stateLock) {
            renameCount++
            if(renameChangesId) "renamed-$renameCount" else documentId
        }
        docs[id]=old.copy(id=id,name=displayName)
        if(corruptOnRename) old.file.appendBytes(byteArrayOf(0x5a.toByte()))
        return id
    }

    override fun deleteDocument(documentId:String) {
        if(rejectDeletes)throw FileNotFoundException("fixture deliberately refuses delete")
        val doc=docs.remove(documentId) ?: throw FileNotFoundException(documentId)
        if(!doc.file.delete())throw FileNotFoundException("fixture file removal failed")
    }

    override fun isChildDocument(parentDocumentId:String,documentId:String):Boolean =
        parentDocumentId=="root" && docs.containsKey(documentId)

    override fun openDocument(
        documentId:String,mode:String,signal:CancellationSignal?,
    ):ParcelFileDescriptor {
        val doc=docs[documentId] ?: throw FileNotFoundException(documentId)
        val flags=if(mode.contains("w"))
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE
        else ParcelFileDescriptor.MODE_READ_ONLY
        return ParcelFileDescriptor.open(doc.file,flags)
    }

    private fun docValues(doc:Doc):Map<String,Any?> = mapOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID to doc.id,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME to doc.name,
        DocumentsContract.Document.COLUMN_MIME_TYPE to doc.mime,
        DocumentsContract.Document.COLUMN_FLAGS to
            (DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                DocumentsContract.Document.FLAG_SUPPORTS_DELETE or
                DocumentsContract.Document.FLAG_SUPPORTS_RENAME),
        DocumentsContract.Document.COLUMN_SIZE to doc.file.length(),
    )

    private fun cursor(columns:Array<out String>,values:Map<String,Any?>):MatrixCursor =
        MatrixCursor(columns).apply {
            addRow(columns.map { values[it] ?: 0 }.toTypedArray())
        }

    companion object {
        const val AUTHORITY="com.music.aria.fixture.saf"
        private val stateLock=Any()
        private val docs=linkedMapOf<String,Doc>()
        @Volatile private var rejectDeletes=false
        @Volatile private var renameChangesId=true
        @Volatile private var corruptOnRename=false
        private var createCount=0
        private var renameCount=0

        fun grantTreeTo(context:Context,targetPackage:String) {
            val result=context.contentResolver.call(
                AUTHORITY,
                "grantTree",
                null,
                Bundle().apply { putString("targetPackage",targetPackage) },
            )
            check(result?.getBoolean("granted")==true) {
                "SAF fixture provider did not grant tree access to $targetPackage"
            }
        }

        fun reset(rejectDeletes:Boolean,renameChangesId:Boolean=true,corruptOnRename:Boolean=false) = synchronized(stateLock) {
            docs.values.forEach { it.file.delete() }
            docs.clear()
            this.rejectDeletes=rejectDeletes
            this.renameChangesId=renameChangesId
            this.corruptOnRename=corruptOnRename
            createCount=0
            renameCount=0
        }

        fun creates():Int=synchronized(stateLock) { createCount }
        fun renames():Int=synchronized(stateLock) { renameCount }
        fun visibleNames():List<String> = synchronized(stateLock) { docs.values.map { it.name } }
        fun visibleIds():List<String> = synchronized(stateLock) { docs.keys.toList() }
    }
}
