package com.music.aria.diagnostics

import androidx.core.content.FileProvider

/** Separate non-exported provider restricted to explicitly shared diagnostic exports. */
class DiagnosticsFileProvider : FileProvider()
