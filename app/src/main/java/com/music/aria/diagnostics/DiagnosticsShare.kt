package com.music.aria.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

object DiagnosticsShare {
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
