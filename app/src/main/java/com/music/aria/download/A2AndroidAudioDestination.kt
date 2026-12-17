package com.music.aria.download

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * A2 Android publisher endpoint. This does not run automatically after A0:
 * the eventual download manager must call [publishPrivateReceipt] after the
 * user explicitly requested permanent local storage and transport succeeded.
 *
 * Default is a pending MediaStore.Audio row under Music/Aria. A chosen SAF
 * tree uses a temporary filename and rename, which is best effort and cannot
 * promise atomic visibility across all DocumentsProvider implementations.
 * The returned content URI is the library identity seam, never a guessed path.
 */
internal object A2AndroidAudioDestination {
    fun publishPrivateReceipt(
        context:Context,
        source:File,
        displayName:String,
        receivedBytes:Long,
        observedSha256:String,
        isCancelled:()->Boolean={false},
        onDestinationReserved:(String)->Unit={},
        onDestinationIdentityChanged:(String,String)->Unit={_,_->
            throw IOException("A2 changed provider identity requires durable reconciliation")
        },
        onDestinationAborted:(String)->Unit={},
        directories:List<String> = emptyList(),
    ):A2LocalAudioPublisher.Published {
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "A2 publication must not block Android main thread"
        }
        val folders=directories.toList()
        require(folders.size<=6 && folders.all(A4CatalogStorageLayout::validSegment))
        val app=context.applicationContext
        val resolution=A1AndroidDownloadDestination.current(app)
        val target=(resolution as? A1DownloadDestinationPolicy.Resolution.Ready)?.target
            ?:throw IOException("A2 destination requires folder re-selection")
        return A2LocalAudioPublisher.publish(
            source,displayName,receivedBytes,observedSha256,
            object:A2LocalAudioPublisher.DestinationFactory {
                override fun createPending(
                    name:String,mime:String
                ):A2LocalAudioPublisher.PendingDestination =
                    when(target) {
                        is A1DownloadDestinationPolicy.Target.SharedMusic ->
                            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.Q)
                                newMediaStoreRow(app,name,mime,target.relativePath+
                                    folders.joinToString("/",postfix=if(folders.isEmpty())"" else "/"))
                            else throw IOException("A2 legacy shared media publishing requires an API26-28 adapter")
                        is A1DownloadDestinationPolicy.Target.GrantedTree ->
                            newDocumentTreeEntry(app,Uri.parse(target.treeUri),name,mime,folders,isCancelled)
                    }
            },onDestinationReserved,onDestinationIdentityChanged,onDestinationAborted,isCancelled
        )
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun newMediaStoreRow(
        context:Context,name:String,mime:String,relativePath:String
    ):A2LocalAudioPublisher.PendingDestination {
        val resolver=context.contentResolver
        val collection=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        // Preserve existing user files instead of accepting MediaStore's
        // implicit ' (1)' filename collision fallback.
        val exists=try {
            resolver.query(collection,arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(name,relativePath),null)?.use{it.moveToFirst()}
                ?:throw IOException("A2 cannot check existing MediaStore names")
        }catch(e:Exception) {
            if(e is IOException)throw e
            throw IOException("A2 MediaStore preflight failed",e)
        }
        if(exists)throw IOException("A2 destination filename already exists")
        val uri=resolver.insert(collection,ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(MediaStore.MediaColumns.MIME_TYPE,mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,relativePath)
            put(MediaStore.MediaColumns.IS_PENDING,1)
        })?:throw IOException("A2 could not reserve pending audio row")
        return object:A2LocalAudioPublisher.PendingDestination {
            override fun recoveryUri():String=uri.toString()

            override fun openStream():OutputStream=
                resolver.openOutputStream(uri,"w")
                    ?:throw IOException("A2 MediaStore pending stream unavailable")

            override fun publish():String {
                val actual=resolver.query(uri,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.RELATIVE_PATH),
                    null,null,null)?.use{
                    if(it.moveToFirst())it.getString(0) to it.getString(1) else null
                }
                if(actual!=(name to relativePath))throw IOException("A2 media provider renamed or moved destination")
                val count=resolver.update(uri,ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING,0)
                },null,null)
                if(count!=1)throw IOException("A2 cannot publish pending audio")
                return uri.toString()
            }

            override fun abort():Boolean =
                runCatching { resolver.delete(uri,null,null)>0 }.getOrDefault(false)
        }
    }

    private fun newDocumentTreeEntry(
        context:Context,tree:Uri,name:String,mime:String,folders:List<String>,isCancelled:()->Boolean
    ):A2LocalAudioPublisher.PendingDestination {
        // Fail closed if permission was lost between opening settings and now.
        val stillSelected=A1AndroidDownloadDestination.current(context)
        val selected=(stillSelected as?
            A1DownloadDestinationPolicy.Resolution.Ready)?.target as?
            A1DownloadDestinationPolicy.Target.GrantedTree
        if(selected?.treeUri!=tree.toString() ||
            !DocumentsContract.isTreeUri(tree)) {
            throw IOException("A2 SAF folder permission is no longer available")
        }
        return A2SafDocumentDestination.createPending(
            context.contentResolver,tree,name,mime,folders,isCancelled)
    }
}

/**
 * SAF destination adapter kept separate so an Android DocumentsProvider fixture
 * can exercise real DocumentsContract create/rename/query/delete semantics.
 * It deliberately does not claim rename atomicity or URI stability.
 */
internal object A2SafDocumentDestination {
    fun createPending(
        resolver:ContentResolver,tree:Uri,name:String,mime:String,
        folders:List<String> = emptyList(),isCancelled:()->Boolean={false},
    ):A2LocalAudioPublisher.PendingDestination {
        if(!DocumentsContract.isTreeUri(tree))
            throw IOException("A2 invalid SAF tree URI")
        require(folders.size<=6 && folders.all(A4CatalogStorageLayout::validSegment))
        val root=try {
            DocumentsContract.buildDocumentUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree))
        }catch(e:Exception) {
            throw IOException("A2 invalid SAF root",e)
        }
        val parent=resolveDirectory(resolver,tree,root,folders,isCancelled)
        if(hasChildName(resolver,tree,parent,name))
            throw IOException("A2 destination filename already exists")
        val tempName=".aria-${UUID.randomUUID()}.partial"
        val temp=DocumentsContract.createDocument(resolver,parent,mime,tempName)
            ?:throw IOException("A2 cannot create temporary SAF document")
        var created:Uri=temp
        return object:A2LocalAudioPublisher.PendingDestination {
            override fun recoveryUri():String=temp.toString()
            override fun currentUri():String=created.toString()

            override fun openStream():OutputStream=
                resolver.openOutputStream(created,"w")
                    ?:throw IOException("A2 SAF temporary document cannot be written")

            override fun publish():String {
                if(hasChildName(resolver,tree,parent,name))
                    throw IOException("A2 destination filename appeared during copy")
                val renamed=DocumentsContract.renameDocument(resolver,created,name)
                    ?:throw IOException("A2 SAF provider cannot finalize document")
                // Update immediately: later verification may throw, but A2 can
                // still record this provider-returned identity before abort.
                created=renamed
                val actual=resolver.query(renamed,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null,null,null)?.use{
                    if(it.moveToFirst())it.getString(0) else null
                }
                if(actual!=name)
                    throw IOException("A2 SAF provider did not preserve filename")
                return renamed.toString()
            }

            override fun abort():Boolean {
                val removed=runCatching {
                    DocumentsContract.deleteDocument(resolver,created)
                }.getOrDefault(false)
                if(created!=temp)
                    runCatching { DocumentsContract.deleteDocument(resolver,temp) }
                return removed
            }
        }
    }

    /** Resolve only exact children below the granted root. Never delete folders on rollback. */
    private fun resolveDirectory(
        resolver:ContentResolver,tree:Uri,root:Uri,folders:List<String>,isCancelled:()->Boolean,
    ):Uri {
        var parent=root
        for(name in folders) {
            if(isCancelled() || Thread.currentThread().isInterrupted)
                throw IOException("A2 directory resolution cancelled")
            val before=directoryChildren(resolver,tree,parent,name)
            val chosen=when {
                before.size>1 -> throw IOException("A2 ambiguous SAF directory")
                before.size==1 -> before.single()
                else -> {
                    val created=DocumentsContract.createDocument(resolver,parent,
                        DocumentsContract.Document.MIME_TYPE_DIR,name)
                        ?:throw IOException("A2 cannot create SAF directory")
                    val after=directoryChildren(resolver,tree,parent,name).singleOrNull()
                        ?:throw IOException("A2 cannot verify new SAF directory")
                    if(after.id!=DocumentsContract.getDocumentId(created) ||
                        created.authority!=tree.authority)
                        throw IOException("A2 unexpected created directory identity")
                    after
                }
            }
            if(chosen.name!=name || chosen.mime!=DocumentsContract.Document.MIME_TYPE_DIR)
                throw IOException("A2 directory name or type conflict")
            parent=DocumentsContract.buildDocumentUriUsingTree(tree,chosen.id)
        }
        return parent
    }

    private data class DirectoryChild(val id:String,val name:String,val mime:String)
    private fun directoryChildren(
        resolver:ContentResolver,tree:Uri,parent:Uri,expectedName:String,
    ):List<DirectoryChild> {
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,
            DocumentsContract.getDocumentId(parent))
        return resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE),
            null,null,null)?.use { cursor ->
            val result=mutableListOf<DirectoryChild>()
            while(cursor.moveToNext()) {
                val name=cursor.getString(1) ?:throw IOException("A2 missing SAF child name")
                if(!name.equals(expectedName,ignoreCase=true))continue
                val id=cursor.getString(0)?.takeIf(String::isNotBlank)
                    ?:throw IOException("A2 missing SAF child identity")
                val mime=cursor.getString(2) ?:throw IOException("A2 missing SAF child type")
                result.add(DirectoryChild(id,name,mime))
                if(result.size>1)break
            }
            result
        } ?:throw IOException("A2 cannot inspect SAF directories")
    }

    private fun hasChildName(
        resolver:ContentResolver,tree:Uri,parent:Uri,expectedName:String,
    ):Boolean {
        val children=try {
            DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                DocumentsContract.getDocumentId(parent))
        }catch(e:Exception) {
            throw IOException("A2 SAF children cannot be resolved",e)
        }
        return try{
            resolver.query(children,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,null,null)?.use { cursor ->
                var found=false
                while(cursor.moveToNext()) {
                    if(cursor.getString(0)?.equals(expectedName,ignoreCase=true)==true) {
                        found=true;break
                    }
                }
                found
            }?:throw IOException("A2 cannot inspect SAF destination conflicts")
        }catch(e:Exception) {
            if(e is IOException)throw e
            throw IOException("A2 SAF destination inspection failed",e)
        }
    }
}
