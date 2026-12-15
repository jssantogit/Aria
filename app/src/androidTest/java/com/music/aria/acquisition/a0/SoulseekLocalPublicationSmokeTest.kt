package com.music.aria.acquisition.a0

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.download.A1AndroidDownloadDestination
import com.music.aria.download.A1DownloadDestinationPolicy
import com.music.aria.download.A2AndroidAudioDestination
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Local owned fixture only. No Soulseek account, external peer, music catalog,
 * network request or copyright-dependent audio is touched.
 */
@RunWith(AndroidJUnit4::class)
class SoulseekLocalPublicationSmokeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun destinationSettingsNoLongerClaimFeatureIsUpcoming() {
        assertFalse(context.getString(com.music.aria.R.string.acquisition_destination_title)
            .contains("prepara", ignoreCase = true))
        assertTrue(context.getString(com.music.aria.R.string.acquisition_quality_separate)
            .contains("Soulseek", ignoreCase = true))
    }

    @Test fun forgedSafGrantIsRejectedAndDefaultDestinationRemainsSelected() {
        assertTrue(A1AndroidDownloadDestination.reset(context))
        try {
            val forged = Uri.parse("content://com.bitchord.invalid.documents/tree/not-a-grant")
            assertFalse(A1AndroidDownloadDestination.select(context, forged))
            val destination = A1AndroidDownloadDestination.current(context)
            assertTrue(destination is A1DownloadDestinationPolicy.Resolution.Ready)
            assertTrue((destination as A1DownloadDestinationPolicy.Resolution.Ready).target
                is A1DownloadDestinationPolicy.Target.SharedMusic)
        } finally { A1AndroidDownloadDestination.reset(context) }
    }

    @Test fun publishedOwnedWavIsReadableOfflineAndCleanlyRemoved() {
        // MediaStore.Audio default-pending route is intentionally API29+ only.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        assertTrue(A1AndroidDownloadDestination.reset(context))
        val name = "bitchord-instrumented-" + UUID.randomUUID() + ".wav"
        val fixture = File(context.cacheDir, "bitchord-owned-" + UUID.randomUUID() + ".wav")
        // Valid minimum RIFF/WAVE header with a tiny in-memory PCM sample.
        val bytes = ByteArray(48).apply {
            "RIFF".toByteArray().copyInto(this, 0)
            "WAVE".toByteArray().copyInto(this, 8)
            "fmt ".toByteArray().copyInto(this, 12)
            "data".toByteArray().copyInto(this, 36)
        }
        fixture.writeBytes(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val executor = Executors.newSingleThreadExecutor()
        var savedUri: Uri? = null
        try {
            val result = executor.submit<com.music.aria.download.A2LocalAudioPublisher.Published> {
                A2AndroidAudioDestination.publishPrivateReceipt(
                    context, fixture, name, bytes.size.toLong(), digest
                )
            }.get(30, TimeUnit.SECONDS)
            savedUri = Uri.parse(result.contentUri)
            assertEquals(bytes.size.toLong(), result.byteCount)
            assertEquals(digest, result.sha256Hex)
            assertEquals("content", savedUri?.scheme)
            val offlineBytes = context.contentResolver.openInputStream(checkNotNull(savedUri))!!.use { it.readBytes() }
            assertArrayEquals(bytes, offlineBytes)
        } finally {
            savedUri?.let { context.contentResolver.delete(it, null, null) }
            fixture.delete()
            executor.shutdownNow()
            A1AndroidDownloadDestination.reset(context)
        }
    }

    @Test fun acquisitionTraceSurvivesActualDiagnosticZipExport() {
        val diagnostics=com.music.aria.diagnostics.Diagnostics
        val tracer=A0AcquisitionDiagnostics
        val root=tracer.newScope()
        val slot=tracer.childScope(root,1)
        val job=java.util.UUID.randomUUID().toString()
        val ref=checkNotNull(tracer.receiptReference(job))
        tracer.emit(root,A0AcquisitionDiagnostics.Phase.ACTION_START,count=2)
        tracer.emit(root,A0AcquisitionDiagnostics.Phase.QUEUE_ACCEPTED,count=2)
        tracer.receipt(root,job,A0AcquisitionDiagnostics.Phase.RECEIPT_LINK,slot=1)
        tracer.detail(slot,A0AcquisitionDiagnostics.Phase.EXECUTOR_STAGE,
            stage=A0AutoAcquisitionExecutor.DiagnosticStage.POST_TRANSFER_GATE,
            reason=A0AcquisitionDiagnostics.Fault.IO,slot=1)
        tracer.receipt(0,job,A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
            A0AcquisitionDiagnostics.AdmissionReason.INDEX_OVERLAY_APPLIED)
        val events=diagnostics.recentEvents().filter { it.name=="soulseek_acquisition_v1" }
        assertTrue(events.any { it.metadata["phase"]=="SCOPE_LINK" &&
            it.metadata["scope"]==slot.toString() && it.metadata["parent_scope"]==root.toString() })
        assertTrue(events.any { it.metadata["phase"]=="LIBRARY_STEP" && it.metadata["receipt_ref"]==ref })
        val export=diagnostics.createExport()
        try {
            java.util.zip.ZipFile(export).use { zip ->
                val entries=zip.entries().asSequence().filter {
                    !it.isDirectory && it.size in 1L..8_388_608L
                }.toList()
                val logs=entries.filter { it.name.contains("recent",true) }
                assertTrue("Expected exported recent event log",logs.isNotEmpty())
                val text=logs.joinToString("\n") { zip.getInputStream(it).bufferedReader().use { r -> r.readText() } }
                assertTrue(text.contains("soulseek_acquisition_v1"))
                assertTrue(text.contains("SCOPE_LINK"))
                assertTrue(text.contains("POST_TRANSFER_GATE"))
                assertTrue(text.contains("INDEX_OVERLAY_APPLIED"))
                assertTrue(text.contains(ref))
                assertFalse("Raw job ID must never appear in export",text.contains(job))
            }
        } finally { export.delete() }
    }

    @Test fun catalogHierarchyPublishesCanonicalTrackNameAndDiscFolder() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        assertTrue(A1AndroidDownloadDestination.reset(context))
        val release = com.music.aria.download.A4CatalogStorageLayout.Release(
            "Pop", "K-Pop", "ILLIT", "EP", "SUPER REAL ME " + UUID.randomUUID(), true,
        )
        val plan = com.music.aria.download.A4CatalogStorageLayout.plan(
            release, "Magnetic", 2, 2, "wav",
        )
        assertEquals("02 - Magnetic.wav", plan.fileName)
        assertEquals("Disco 2", plan.directories.last())
        val expectedPath = A1DownloadDestinationPolicy.DEFAULT_RELATIVE_PATH +
            plan.directories.joinToString("/", postfix = "/")
        val fixture = File(context.cacheDir, "aria-hierarchy-" + UUID.randomUUID() + ".wav")
        val bytes = ByteArray(48).apply {
            "RIFF".toByteArray().copyInto(this, 0)
            "WAVE".toByteArray().copyInto(this, 8)
            "fmt ".toByteArray().copyInto(this, 12)
            "data".toByteArray().copyInto(this, 36)
        }
        fixture.writeBytes(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val executor = Executors.newSingleThreadExecutor()
        var savedUri: Uri? = null
        try {
            val result = executor.submit<com.music.aria.download.A2LocalAudioPublisher.Published> {
                A2AndroidAudioDestination.publishPrivateReceipt(
                    context, fixture, plan.fileName, bytes.size.toLong(), digest,
                    directories = plan.directories,
                )
            }.get(30, TimeUnit.SECONDS)
            savedUri = Uri.parse(result.contentUri)
            val row = context.contentResolver.query(
                checkNotNull(savedUri),
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.IS_PENDING,
                ), null, null, null,
            )!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                Triple(cursor.getString(0), cursor.getString(1), cursor.getInt(2))
            }
            assertEquals(plan.fileName, row.first)
            assertEquals(expectedPath, row.second)
            assertEquals(0, row.third)
            val actual = context.contentResolver.openInputStream(checkNotNull(savedUri))!!
                .use { it.readBytes() }
            assertArrayEquals(bytes, actual)
        } finally {
            savedUri?.let { context.contentResolver.delete(it, null, null) }
            fixture.delete()
            executor.shutdownNow()
            A1AndroidDownloadDestination.reset(context)
        }
    }
}
