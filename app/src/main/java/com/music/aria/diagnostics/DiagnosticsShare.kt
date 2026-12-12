package com.music.aria.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.IOException
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

object DiagnosticsShare {
    /** Called from IO. Keep a partial download invisible and remove it on failure.
     * The private ZIP remains available even if publication fails. */
    @RequiresApi(29)
    fun saveToDownloads(context: Context, report: File): Uri {
        require(report.isFile && report.extension.equals("zip", true)) { "Relatório ZIP indisponível" }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, report.name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Aria")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Não foi possível criar o arquivo em Downloads")
        return publishDiagnosticDownload(uri, write = { copyToDocument(context, report, uri) },
            publish = {
                val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, published, null, null) == 1) { "Não foi possível publicar o ZIP" }
            }, rollback = { resolver.delete(uri, null, null) })
    }

    /** Storage Access Framework destination for Android 26–28. */
    fun copyToDocument(context: Context, report: File, destination: Uri) {
        require(report.isFile && report.extension.equals("zip", true)) { "Relatório ZIP indisponível" }
        val output = context.contentResolver.openOutputStream(destination, "w")
            ?: throw IOException("Não foi possível abrir o destino")
        output.use { out -> report.inputStream().buffered().use { it.copyTo(out) } }
    }

    fun createIntent(context: Context, report: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.diagnostics-files",
            report,
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = if (report.extension.equals("zip", ignoreCase = true)) "application/zip" else "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("Aria diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/** Roll back only the new public row, never the private report or capture. */
internal fun <T> publishDiagnosticDownload(destination: T, write: () -> Unit,
    publish: () -> Unit, rollback: () -> Unit): T {
    try {
        write()
        publish()
        return destination
    } catch (error: Throwable) {
        runCatching { rollback() }.exceptionOrNull()?.let { error.addSuppressed(it) }
        throw error
    }
}
