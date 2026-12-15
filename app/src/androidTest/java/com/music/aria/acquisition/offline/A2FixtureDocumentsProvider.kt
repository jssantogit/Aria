package com.music.aria.acquisition.offline

import android.content.Context
import android.os.Bundle

/** Instrumentation-side facade. The separate test APK provider process uses Java only. */
object A2FixtureDocumentsProvider {
    const val AUTHORITY = "com.music.aria.fixture.saf"
    const val CONTROL_AUTHORITY = "com.music.aria.fixture.control"
    @Volatile private var clientContext:Context?=null

    private fun controlCall(context:Context,method:String,extras:Bundle?=null):Bundle? =
        context.contentResolver.call(CONTROL_AUTHORITY,method,null,extras)

    fun reset(
        context:Context,
        rejectDeletes:Boolean,
        renameChangesId:Boolean=true,
        corruptOnRename:Boolean=false,
    ) {
        clientContext=context.applicationContext
        val result=controlCall(context,"reset",Bundle().apply {
            putBoolean("rejectDeletes",rejectDeletes)
            putBoolean("renameChangesId",renameChangesId)
            putBoolean("corruptOnRename",corruptOnRename)
        })
        check(result?.getBoolean("ok")==true) { "SAF fixture reset failed" }
    }

    fun reset(rejectDeletes:Boolean,renameChangesId:Boolean=true,corruptOnRename:Boolean=false) {
        reset(requireNotNull(clientContext),rejectDeletes,renameChangesId,corruptOnRename)
    }

    fun grantTreeTo(context:Context,targetPackage:String) {
        clientContext=context.applicationContext
        val result=controlCall(context,"grantTree",Bundle().apply {
            putString("targetPackage",targetPackage)
        })
        check(result?.getBoolean("ok")==true) {
            "SAF fixture control provider did not grant tree access to $targetPackage"
        }
    }

    private fun stats():Bundle = requireNotNull(controlCall(
        requireNotNull(clientContext),"stats")) { "SAF fixture stats unavailable" }

    fun creates():Int=stats().getInt("creates")
    fun renames():Int=stats().getInt("renames")
    fun visibleNames():List<String> = stats().getStringArrayList("names")?.toList().orEmpty()
    fun visibleIds():List<String> = stats().getStringArrayList("ids")?.toList().orEmpty()
}
