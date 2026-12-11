package com.music.aria

import com.music.aria.data.providers.*
import org.junit.Assert.*
import org.junit.Test

class DiscogsNativeProviderIsolationTest {
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val apple = BuiltInProviderKeys.ITUNES
    private val discogs = BuiltInProviderKeys.DISCOGS
    private val catalogue = setOf(mb, apple, discogs)

    @Test fun discogsOwnsBothBrowseCapabilitiesWithMusicBrainzAndAppleDisabled() {
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = listOf(
                BuiltInProviderDescriptors.musicBrainz(),
                BuiltInProviderDescriptors.itunes(ProviderReadiness.READY),
                BuiltInProviderDescriptors.discogs(
                    tokenConfigured = true, implemented = true,
                ),
            ),
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(
                    ProviderChoice(mb, false, 0),
                    ProviderChoice(apple, false, 1),
                    ProviderChoice(discogs, true, 2),
                ),
                ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                    ProviderChoice(mb, false, 0),
                    ProviderChoice(apple, false, 1),
                    ProviderChoice(discogs, true, 2),
                ),
                ProviderCapability.EDITION_METADATA to listOf(
                    ProviderChoice(discogs, false, 0),
                ),
            ),
        ))
        assertEquals(listOf(discogs), orderedCatalogProviders(
            gate, ProviderCapability.CATALOG_SEARCH, catalogue,
        ))
        assertEquals(listOf(discogs), orderedCatalogProviders(
            gate, ProviderCapability.EDITORIAL_DISCOGRAPHY, catalogue,
        ))
        assertNull(gate.open(ProviderCapability.CATALOG_SEARCH, mb))
        assertNull(gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, mb))
        assertNull(gate.open(ProviderCapability.EDITION_METADATA, discogs))
        assertNotNull(gate.open(ProviderCapability.CATALOG_SEARCH, discogs))
        assertNotNull(gate.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, discogs))
    }

    @Test fun suspendedRuntimeNeverExposesDiscogsRegardlessOfToken() {
        for (tokenConfigured in listOf(false, true)) {
            val inventory = ProviderCapabilityRegistry.inventory(
                discogsImplemented = true,
                discogsTokenConfigured = tokenConfigured,
            )
            val entries = inventory.filter { it.key == discogs }
            assertEquals(setOf(
                ProviderCapability.CATALOG_SEARCH,
                ProviderCapability.EDITORIAL_DISCOGRAPHY,
                ProviderCapability.EDITION_METADATA,
            ), entries.map { it.capability }.toSet())
            assertTrue(entries.all { it.readiness == ProviderReadiness.BLOCKED })
            assertTrue(entries.all { it.tab == ProviderSettingsTab.CATALOG })
            assertTrue(entries.none { it.supportsReordering })
            assertTrue(ProviderCapabilityRegistry.visibleInventory(inventory).none {
                it.key == discogs
            })

            // A saved opt-in may remain for eventual restoration, but the
            // current runtime registry cannot grant any Discogs capability.
            val choices = entries.associate { entry ->
                entry.capability to listOf(ProviderChoice(discogs, true, 0))
            }
            val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors = ProviderCapabilityRegistry.descriptorsFrom(inventory),
                choices = choices,
            ))
            entries.forEach { entry ->
                assertNull(gate.open(entry.capability, discogs))
            }
        }
    }
}
