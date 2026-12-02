package com.music.aria.acquisition.offline

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.acquisition.a0.A0AndroidAutoAcquisitionEngine
import com.music.aria.acquisition.a0.A0AndroidAutoConsent
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.download.SoulseekBatchPlan
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Real Android SharedPreferences and the real worker entrypoint.
 * A private preference namespace prevents these tests from modifying the
 * user's actual consent. The worker must refuse before destination, vault,
 * ledger or any external network access. No peer or media fixture is needed.
 */
@RunWith(AndroidJUnit4::class)
class A0NativeWorkerAuthorizationInstrumentedTest {
    private fun withIsolatedConsent(block:(Context)->Unit) {
        val target=InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedName="aria-test-consent-"+UUID.randomUUID().toString()
        val isolated=object:ContextWrapper(target) {
            override fun getApplicationContext():Context=this
            override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
                assertEquals("Worker reached a different preference before consent",
                    "bitchord_soulseek_auto_v1",name)
                return target.getSharedPreferences(isolatedName,mode)
            }
        }
        try { block(isolated) } finally { target.deleteSharedPreferences(isolatedName) }
    }

    private fun assertRefused(context:Context,ticket:A0AndroidAutoConsent.Ticket?) {
        val entries=listOf(SoulseekBatchPlan.Entry(
            "fixture-track","Fixture Artist - Fixture Song","Fixture Album",180))
        var refusals=0
        var released=0
        var searching=0
        var transferring=0
        val report=A0AndroidAutoAcquisitionEngine.run(
            context,entries,A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
            userRequested=true,isCancelled={false},
            admittedGeneration=0L,admittedConsent=ticket,
            onPreReservationRefused={refusals++},
            onUnusedReservationReleased={released++},
            onSlotSearching={searching++},
            onSlotTransferring={transferring++},
        )
        assertEquals(1,refusals)
        assertEquals(0,released)
        assertEquals(0,searching)
        assertEquals(0,transferring)
        assertEquals(0,report.searches)
        assertEquals(0,report.batch.attempts)
        assertEquals(0,report.batch.published)
    }

    @Test fun workerCannotUseAnAbsentConsentTicketEvenWhenEnabled() =
        withIsolatedConsent { context ->
            assertTrue(A0AndroidAutoConsent.enabled(context))
            assertNotNull(A0AndroidAutoConsent.capture(context))
            assertRefused(context,null)
        }

    @Test fun disabledThenReenabledConsentCannotReviveQueuedWorker() =
        withIsolatedConsent { context ->
            val old=checkNotNull(A0AndroidAutoConsent.capture(context))
            assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,false))
            assertTrue(A0AndroidAutoConsent.updateFromUserAction(context,true))
            assertTrue(A0AndroidAutoConsent.enabled(context))
            assertFalse(A0AndroidAutoConsent.isCurrent(context,old))
            assertRefused(context,old)
        }
}
