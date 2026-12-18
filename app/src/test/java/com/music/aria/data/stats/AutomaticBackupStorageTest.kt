package com.music.aria.data.stats

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AutomaticBackupStorageTest {
    private lateinit var context: Context
    private val directory = Uri.parse("content://aria-backup-test/tree/test")
    private val preferences get() = AutomaticBackup.preferences(context)

    @Before fun clear() {
        context = RuntimeEnvironment.getApplication()
        preferences.edit().clear().commit()
    }

    @After fun cleanup() {
        preferences.edit().clear().commit()
    }

    @Test fun legacyAndNewDefaultToAllButAnEmptySaveDoesNotChangeAnyPreference() = runTest {
        assertEquals(BackupComponent.all, AutomaticBackup.state(context).selected)
        assertEquals(0L, AutomaticBackup.state(context).lastSuccess)
        preferences.edit().putString("directory", directory.toString()).putInt("hours", 24)
            .putInt("chosen_hours", 24).putString("generation", "old-generation")
            .putLong("last_success", 1700L).putBoolean("last_failed", true).commit()
        val legacy = AutomaticBackup.state(context)
        assertEquals(BackupComponent.all, legacy.selected)
        val before = preferences.all
        assertFalse(AutomaticBackup.setSelection(context, emptySet()))
        assertEquals(before, preferences.all)

        val subset = setOf(BackupComponent.RATINGS, BackupComponent.DOWNLOADS)
        assertTrue(AutomaticBackup.setSelection(context, subset))
        assertEquals(setOf("RATINGS", "DOWNLOADS"), preferences.getStringSet("selected_components", null))
        assertEquals(legacy.copy(selected = subset), AutomaticBackup.state(context))
        assertEquals(before, preferences.all - "selected_components")
    }

    @Test fun corruptExplicitSelectionDoesNotSilentlyWidenToAll() = runTest {
        preferences.edit().putStringSet("selected_components", setOf("UNKNOWN", "RATINGS")).commit()
        assertTrue(AutomaticBackup.state(context).selected.isEmpty())
        assertTrue(AutomaticBackup.setSelection(context, setOf(BackupComponent.PLAYBACK)))
        assertEquals(setOf(BackupComponent.PLAYBACK), AutomaticBackup.state(context).selected)
    }

    @Test fun realAutomaticFileContainsOnlySelectedComponentsAndOnlyItsSuccessUpdatesTime() = runTest {
        authorize()
        val provider = TestBackupDocuments(context)
        val authority = requireNotNull(directory.authority)
        provider.attachInfo(context, ProviderInfo().apply {
            this.authority = authority
            applicationInfo = context.applicationInfo
            exported = true
            grantUriPermissions = true
        })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        try {
            val initial = setOf(BackupComponent.APPEARANCE, BackupComponent.DOWNLOADS)
            assertTrue(AutomaticBackup.setSelection(context, initial))
            assertEquals(0L, AutomaticBackup.state(context).lastSuccess)
            assertTrue(AutomaticBackup.runScheduled(context, "scheduled") == true)
            val result = BackupCenterFormat.decode(provider.outputs.values.single().readText())
            assertEquals(initial, result.available)
            val last = AutomaticBackup.state(context).lastSuccess
            assertTrue(last > 0L)
            assertFalse(AutomaticBackup.state(context).failed)

            provider.failWrites = true
            assertTrue(AutomaticBackup.runScheduled(context, "scheduled") == false)
            assertEquals(last, AutomaticBackup.state(context).lastSuccess)
            assertTrue(AutomaticBackup.state(context).failed)
            assertEquals(1, provider.outputs.size) // Only the new failed document was deleted.

            val next = setOf(BackupComponent.DOWNLOADS)
            assertTrue(AutomaticBackup.setSelection(context, next))
            assertEquals(last, AutomaticBackup.state(context).lastSuccess)
            assertTrue(AutomaticBackup.state(context).failed)
            assertNull(AutomaticBackup.runScheduled(context, "stale"))
            assertEquals(1, provider.outputs.size)

            val manual = File.createTempFile("aria-manual-backup", ".json", context.cacheDir)
            try {
                BackupCenter.create(context, next, Uri.fromFile(manual)).getOrThrow()
                assertEquals(last, AutomaticBackup.state(context).lastSuccess)
                assertTrue(AutomaticBackup.state(context).failed)
            } finally {
                manual.delete()
            }

            // A destination/schedule edit revokes an in-flight write, not
            // the prior successful file or its shown completion timestamp.
            provider.failWrites = false
            provider.beforeOpen = { preferences.edit().putString("generation", "replaced").commit() }
            assertTrue(AutomaticBackup.runScheduled(context, "scheduled") == false)
            assertEquals(last, AutomaticBackup.state(context).lastSuccess)
            assertEquals(1, provider.outputs.size)
        } finally {
            provider.outputs.values.forEach { it.delete() }
        }
    }

    @Test fun inFlightLeaseKeepsItsSnapshotAndLaterWorkReadsTheNewSelection() = runTest {
        authorize()
        val before = setOf(BackupComponent.DOWNLOADS)
        val after = setOf(BackupComponent.APPEARANCE)
        assertTrue(AutomaticBackup.setSelection(context, before))
        val selections = mutableListOf<Set<BackupComponent>>()
        AutomaticBackup.runScheduled(context, "scheduled") { _, _, selected, stillAuthorized ->
            selections += selected
            assertTrue(AutomaticBackup.setSelection(context, after))
            assertTrue(stillAuthorized())
            Result.success(Unit)
        }
        AutomaticBackup.runScheduled(context, "scheduled") { _, _, selected, stillAuthorized ->
            selections += selected
            assertTrue(stillAuthorized())
            Result.failure(IllegalStateException("synthetic write failure"))
        }
        assertEquals(listOf(before, after), selections)
        assertEquals("scheduled", AutomaticBackup.state(context).generation)
        assertEquals(24, AutomaticBackup.state(context).hours)
    }

    private fun authorize() {
        context.contentResolver.takePersistableUriPermission(
            directory, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        preferences.edit().putString("generation", "scheduled").putString("directory", directory.toString())
            .putInt("hours", 24).putInt("chosen_hours", 24).commit()
        assertTrue(AutomaticBackup.state(context).grantValid)
    }

    /** Minimal in-process SAF backend; the worker and backup writer use their real production path. */
    private class TestBackupDocuments(private val application: Context) : ContentProvider() {
        val outputs = linkedMapOf<Uri, File>()
        var failWrites = false
        var beforeOpen: () -> Unit = {}
        private var next = 0

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
            "android:createDocument" -> {
                val uri = Uri.parse("content://aria-backup-test/tree/test/document/backup${++next}")
                outputs[uri] = File.createTempFile("aria-auto-test", ".json", application.cacheDir)
                Bundle().apply { putParcelable("uri", uri) }
            }
            "android:deleteDocument" -> {
                @Suppress("DEPRECATION")
                val uri = extras?.getParcelable<Uri>("uri")
                outputs.remove(uri)?.delete()
                Bundle()
            }
            else -> throw UnsupportedOperationException(method)
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (failWrites) throw FileNotFoundException()
            beforeOpen()
            return ParcelFileDescriptor.open(requireNotNull(outputs[uri]),
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String = "application/json"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
