package com.music.aria.data.listening

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.FileProvider

/**
 * Robolectric gives each test a different filesDir under the same authority.
 * AndroidX caches paths by authority. Attach a fresh provider, as Android does
 * at process startup, so the manifest roots resolve against this test's filesDir.
 */
internal fun attachPlaylistCoverTestProvider(context: Context) {
    val authority = "${context.packageName}.fileprovider"
    val info = requireNotNull(
        context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA)
    )
    check(!info.exported && info.grantUriPermissions)
    FileProvider().attachInfo(context, info)
}
