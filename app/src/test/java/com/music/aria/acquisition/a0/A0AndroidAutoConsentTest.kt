package com.music.aria.acquisition.a0

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class A0AndroidAutoConsentTest {
    @Test fun disablingAndReEnablingConsentNeverRestoresAnOlderPreviewRevision() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("bitchord_soulseek_auto_v1",0)
        prefs.edit().clear().commit()
        val original=checkNotNull(A0AndroidAutoConsent.revision(app))
        assertTrue(A0AndroidAutoConsent.enabled(app))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,false))
        val disabled=checkNotNull(A0AndroidAutoConsent.revision(app))
        assertTrue(disabled>original)
        assertFalse(A0AndroidAutoConsent.enabled(app))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,true))
        val restored=checkNotNull(A0AndroidAutoConsent.revision(app))
        assertTrue(restored>disabled)
        assertTrue(A0AndroidAutoConsent.enabled(app))
        assertNotEquals(original,restored)
    }

    @Test fun queuedConsentCannotBeRestoredByAnotherExplicitEnable() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("bitchord_soulseek_auto_v1",0)
        prefs.edit().clear().commit()
        val ticket=checkNotNull(A0AndroidAutoConsent.capture(app))
        assertTrue(A0AndroidAutoConsent.isCurrent(app,ticket))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,false))
        assertNull(A0AndroidAutoConsent.capture(app))
        assertFalse(A0AndroidAutoConsent.isCurrent(app,ticket))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,true))
        assertFalse(A0AndroidAutoConsent.isCurrent(app,ticket))
        val replacement=checkNotNull(A0AndroidAutoConsent.capture(app))
        assertTrue(A0AndroidAutoConsent.isCurrent(app,replacement))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,true))
        assertFalse(A0AndroidAutoConsent.isCurrent(app,replacement))
    }

    @Test fun repairingCorruptionCannotReviveTicketWithSamePersistentRevision() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("bitchord_soulseek_auto_v1",0)
        prefs.edit().clear().commit()
        val before=checkNotNull(A0AndroidAutoConsent.capture(app))
        assertEquals(0L,before.revision)
        prefs.edit().putString("explicit_unattended_selection_revision","invalid").commit()
        assertNull(A0AndroidAutoConsent.capture(app))
        assertFalse(A0AndroidAutoConsent.isCurrent(app,before))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,true))
        val after=checkNotNull(A0AndroidAutoConsent.capture(app))
        assertEquals(before.revision,after.revision)
        assertFalse(A0AndroidAutoConsent.isCurrent(app,before))
        assertTrue(A0AndroidAutoConsent.isCurrent(app,after))
        assertFalse(A0AndroidAutoConsent.isCurrent(app,null))
    }

    @Test fun corruptRevisionFailsClosedUntilAnExplicitUserActionRepairsIt() {
        val app=RuntimeEnvironment.getApplication()
        val prefs=app.getSharedPreferences("bitchord_soulseek_auto_v1",0)
        prefs.edit().clear().putBoolean("explicit_unattended_selection",true)
            .putString("explicit_unattended_selection_revision","invalid").commit()
        assertNull(A0AndroidAutoConsent.revision(app))
        assertTrue(A0AndroidAutoConsent.updateFromUserAction(app,true))
        assertEquals(0L,A0AndroidAutoConsent.revision(app))
        assertTrue(A0AndroidAutoConsent.enabled(app))
    }
}
