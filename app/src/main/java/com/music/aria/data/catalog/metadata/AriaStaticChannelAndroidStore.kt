package com.music.aria.data.catalog.metadata

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** Small signed channel receipt stored independently of APK assets and credentials. */
internal class AriaStaticChannelAndroidStore(context:Context):AriaStaticChannelStore {
    private val directory=File(context.applicationContext.noBackupFilesDir,"aria-static-channel")
    private val base=File(directory,"channel.json")
    private val file=AtomicFile(base)
    override fun read():ByteArray? {
        // AtomicFile has no exists() in our Android SDK. A recovery backup must still be read.
        if(!base.exists()&&!File(base.path+".bak").exists()&&!File(base.path+".new").exists())return null
        return file.openRead().use{input->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true){
                val n=input.read(buffer);if(n<0)break
                if(n==0||n>AriaStaticChannel.MAX_ENVELOPE-out.size())throw java.io.IOException("channel size")
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
    }
    override fun commit(envelope:ByteArray):Boolean {
        if(envelope.size !in 1..AriaStaticChannel.MAX_ENVELOPE)return false
        if(!directory.isDirectory&&!directory.mkdirs())return false
        val stream=try{file.startWrite()}catch(_:Exception){return false}
        return try{stream.write(envelope);file.finishWrite(stream);true}
        catch(_:Exception){file.failWrite(stream);false}
    }
}
