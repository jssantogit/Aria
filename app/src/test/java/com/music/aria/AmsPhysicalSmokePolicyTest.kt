package com.music.aria

import com.music.aria.data.providers.*
import org.junit.Assert.*
import org.junit.Test

class AmsPhysicalSmokePolicyTest {
    @Test fun homologatedNormalBuildsAreReadyButSmokeRemainsIsolated() {
        val smoke = "com.dev.aria.ams.smoke"
        for (debug in listOf(false,true)) {
            for (id in listOf("com.music.aria","com.dev.aria")) {
                assertEquals(ProviderReadiness.READY,amsReadinessForBuild(debug,false,id))
                assertEquals(ProviderReadiness.BLOCKED,amsReadinessForBuild(debug,true,id))
            }
            for (optIn in listOf(false,true)) {
                assertEquals(ProviderReadiness.BLOCKED,
                    amsReadinessForBuild(debug,optIn,"com.dev.aria.ams.smoke.benchmark"))
            }
        }
        assertEquals(ProviderReadiness.READY,amsReadinessForBuild(true,true,smoke))
        assertEquals(ProviderReadiness.BLOCKED,amsReadinessForBuild(false,true,smoke))
        assertEquals(ProviderReadiness.BLOCKED,amsReadinessForBuild(true,false,smoke))
    }

    @Test fun smokeReadinessDoesNotAuthorizeAnyImplicitChoice() {
        val expected = amsReadinessForBuild(BuildConfig.DEBUG,BuildConfig.AMS_PHYSICAL_SMOKE,
            BuildConfig.APPLICATION_ID)
        val inventory = ProviderCapabilityRegistry.inventory()
        val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val registered = inventory.filter { it.key == key }
        val caps = setOf(ProviderCapability.CATALOG_SEARCH,
            ProviderCapability.EDITORIAL_DISCOGRAPHY,ProviderCapability.CHART_MOST_PLAYED,
            ProviderCapability.ARTIST_ARTWORK, ProviderCapability.RELEASE_ARTWORK,
            ProviderCapability.AUDIO_PLAYBACK)
        assertEquals(caps,registered.map { it.capability }.toSet())
        assertTrue(registered.all { it.readiness == expected })
        val descriptors = ProviderCapabilityRegistry.descriptorsFrom(inventory)
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(descriptors))
        for (cap in caps) assertNull(gate.open(cap,key))
        gate.replace(ProviderCapabilityPolicy(descriptors,choices=mapOf(
            ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(key,true,0)),
        )))
        if (expected == ProviderReadiness.READY)
            assertNotNull(gate.open(ProviderCapability.CATALOG_SEARCH,key))
        else assertNull(gate.open(ProviderCapability.CATALOG_SEARCH,key))
        assertNull(gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY,key))
        assertNull(gate.open(ProviderCapability.CHART_MOST_PLAYED,key))
        assertNull(gate.open(ProviderCapability.AUDIO_PLAYBACK,key))
        val preview = registered.single { it.capability == ProviderCapability.AUDIO_PLAYBACK }
        assertEquals(ProviderSettingsTab.AUDIO_AND_EXTENSIONS,preview.tab)
        assertFalse(preview.supportsReordering)
        assertEquals("Apple Music",preview.displayName)
        assertFalse(registered.any { it.capability == ProviderCapability.DOWNLOAD })
    }
}
