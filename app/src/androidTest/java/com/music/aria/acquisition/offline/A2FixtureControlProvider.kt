package com.music.aria.acquisition.offline

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract

/**
 * Test-only control channel. The DocumentsProvider itself remains protected by
 * MANAGE_DOCUMENTS; only this narrow fixture controller is exported.
 */
class A2FixtureControlProvider:ContentProvider() {
    override fun onCreate():Boolean = true

    override fun call(method:String,arg:String?,extras:Bundle?):Bundle? {
        val app=requireNotNull(context)
        return when(method) {
            "reset" -> A2FixtureDocumentsProvider.resetInProvider(
                rejectDeletes=extras?.getBoolean("rejectDeletes") ?: false,
                renameChangesId=extras?.getBoolean("renameChangesId",true) ?: true,
                corruptOnRename=extras?.getBoolean("corruptOnRename") ?: false,
            )
            "stats" -> A2FixtureDocumentsProvider.statsInProvider()
            "grantTree" -> {
                val target=extras?.getString("targetPackage")
                    ?: throw IllegalArgumentException("targetPackage is required")
                val tree=DocumentsContract.buildTreeDocumentUri(
                    A2FixtureDocumentsProvider.AUTHORITY,"root")
                val rootDocument=DocumentsContract.buildDocumentUriUsingTree(tree,"root")
                val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,"root")
                val flags=android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                listOf(tree,rootDocument,children).forEach { uri ->
                    app.grantUriPermission(target,uri,flags)
                }
                Bundle().apply {
                    putBoolean("ok",true)
                    putString("tree",tree.toString())
                    putString("rootDocument",rootDocument.toString())
                    putString("children",children.toString())
                }
            }
            else -> super.call(method,arg,extras)
        }
    }

    override fun query(
        uri:Uri,projection:Array<out String>?,selection:String?,
        selectionArgs:Array<out String>?,sortOrder:String?,
    ):Cursor? = null

    override fun getType(uri:Uri):String? = null
    override fun insert(uri:Uri,values:ContentValues?):Uri? = null
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int = 0
    override fun update(
        uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?,
    ):Int = 0
}
