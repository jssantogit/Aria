package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException

class A0AcquisitionDiagnosticsTest {
    @Test fun typedNetworkFailuresDoNotRequireExceptionMessageOrPeer() {
        val d=A0AcquisitionDiagnostics
        assertEquals(A0AcquisitionDiagnostics.Fault.TIMEOUT,d.fault(SocketTimeoutException("private peer")))
        assertEquals(A0AcquisitionDiagnostics.Fault.CONNECT,d.fault(ConnectException("private ip")))
        assertEquals(A0AcquisitionDiagnostics.Fault.EOF,d.fault(EOFException("private path")))
        assertEquals(A0AcquisitionDiagnostics.Fault.IO,d.fault(IOException("credentials")))
        assertEquals(A0AcquisitionDiagnostics.Fault.ARGUMENT,d.fault(IllegalArgumentException("path")))
        assertEquals(A0AcquisitionDiagnostics.Fault.TIMEOUT,d.fault(IOException(
            "wrapper with private filename",SocketTimeoutException("peer"))))
        assertEquals(A0AcquisitionDiagnostics.Fault.CONNECT,d.fault(IOException(
            "wrapped",IOException("layer 2",ConnectException("ip")))))
    }
    @Test fun receiptCorrelationNeverUsesProviderIdsOrRawJobId() {
        val d=A0AcquisitionDiagnostics
        val job="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val ref=checkNotNull(d.receiptReference(job))
        assertEquals(ref,d.receiptReference(job))
        assertNotEquals(job,ref)
        assertTrue(ref.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(ref,d.receiptReference("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"))
        assertNull(d.receiptReference("apple_music_web:br:song:123"))
        assertNull(d.receiptReference("content://media/external/audio/media/52"))
    }
    @Test fun conversionDiagnosticsAreAllowlistedAndBounded() {
        val d=A0AcquisitionDiagnostics
        val values=d.conversion(d.newScope(),A0AcquisitionDiagnostics.Fault.STATE,
            com.music.aria.data.settings.DownloadConversionFormat.MP3,
            A0AcquisitionDiagnostics.ConversionSource.FLAC,320,elapsedMillis=Long.MAX_VALUE,
            bytes=Long.MAX_VALUE,cover=A0AcquisitionDiagnostics.ConversionCover.PRESENT)
        assertEquals(setOf("scope","stage","format","source","bitrate_kbps","elapsed_ms","bytes","cover","reason"),values.keys)
        assertEquals("320",values["bitrate_kbps"])
        assertEquals("86400000",values["elapsed_ms"])
        assertEquals("1099511627776",values["bytes"])
    }

    @Test fun searchDiagnosticsContainAggregatesAndClampCounters() {
        val d=A0AcquisitionDiagnostics
        val values=d.searchFunnel(d.newScope(),-20,Int.MAX_VALUE,2,3,4,5,6,7,8,9)
        assertEquals("-1",values["slot"])
        assertEquals("100000",values["responses"])
        assertEquals("100000",values["public_files"])
        assertFalse(values.keys.any { it.contains("title_text") || it.contains("path") })
    }
    @Test fun libraryIndexDiagnosticsUseTypedStagesAndFaults() {
        val d=A0AcquisitionDiagnostics
        val scope=d.newScope()
        d.detail(scope,A0AcquisitionDiagnostics.Phase.LIBRARY_STEP,
            stage=A0AcquisitionDiagnostics.LibraryIndexStage.FAILED,reason=A0AcquisitionDiagnostics.Fault.IO)
        assertEquals("FAILED",A0AcquisitionDiagnostics.LibraryIndexStage.FAILED.name)
        assertEquals(A0AcquisitionDiagnostics.Fault.IO,d.fault(IOException("private path")))
    }
    @Test fun scopesArePositiveAndDistinctForSuccessiveAttempts() {
        val a=A0AcquisitionDiagnostics.newScope()
        val b=A0AcquisitionDiagnostics.newScope()
        assertTrue(a>0)
        assertTrue(b>0)
        assertNotEquals(a,b)
    }
}
