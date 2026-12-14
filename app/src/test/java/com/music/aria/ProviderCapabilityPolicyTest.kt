package com.music.aria

import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderOperationalHealth
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.data.providers.ProviderCapabilityRegistry
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.acquireMusicBrainzIndexGenreDiscoveryLease
import com.music.aria.ui.musicBrainzIndexGenreDiscoveryCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCapabilityPolicyTest {
    private val apple = ProviderKey("itunes")
    private val fanart = ProviderKey("fanarttv")
    private val musicBrainz = ProviderKey("musicbrainz")
    private val nasA = ProviderKey("opensubsonic", "nas-a")
    private val nasB = ProviderKey("opensubsonic", "nas-b")

    private fun ready(
        key: ProviderKey,
        capabilities: Set<ProviderCapability>,
    ): ProviderDescriptor = ProviderDescriptor(key, capabilities,
        readiness = ProviderReadiness.READY)

    @Test fun oneReadyCapabilityCannotAuthorizeUnimplementedSibling() {
        val listenbrainz = ProviderKey("listenbrainz")
        val descriptor = ProviderDescriptor(
            listenbrainz,
            setOf(ProviderCapability.LISTENING_STATISTICS, ProviderCapability.PUBLIC_PLAYLISTS),
            readiness = ProviderReadiness.NOT_IMPLEMENTED,
            capabilityReadiness = mapOf(
                ProviderCapability.LISTENING_STATISTICS to ProviderReadiness.READY,
                ProviderCapability.PUBLIC_PLAYLISTS to ProviderReadiness.NOT_IMPLEMENTED,
            ),
        )
        val policy = ProviderCapabilityPolicy(listOf(descriptor), mapOf(
            ProviderCapability.LISTENING_STATISTICS to listOf(ProviderChoice(listenbrainz, true, 0)),
            ProviderCapability.PUBLIC_PLAYLISTS to listOf(ProviderChoice(listenbrainz, true, 0)),
        ))
        assertTrue(policy.permits(ProviderCapability.LISTENING_STATISTICS, listenbrainz))
        assertFalse(policy.permits(ProviderCapability.PUBLIC_PLAYLISTS, listenbrainz))
        assertFalse(policy.status(ProviderCapability.PUBLIC_PLAYLISTS, listenbrainz).implemented)
    }

    @Test fun unimplementedDescriptorsAreExcludedByDefault() {
        val notImplemented = ProviderDescriptor(apple, setOf(ProviderCapability.CATALOG_SEARCH))
        val policy = ProviderCapabilityPolicy(listOf(notImplemented), mapOf(
            ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(apple, true, 0)),
        ))
        assertTrue(policy.eligible(ProviderCapability.CATALOG_SEARCH).isEmpty())
    }

    @Test fun everyProviderIncludingTheLastCanBeDisabledWithoutFallback() {
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(
                ready(apple, setOf(ProviderCapability.CATALOG_SEARCH)),
                ready(musicBrainz, setOf(ProviderCapability.CATALOG_SEARCH)),
            ),
            choices = mapOf(ProviderCapability.CATALOG_SEARCH to listOf(
                ProviderChoice(apple, enabled = false, order = 0),
                ProviderChoice(musicBrainz, enabled = false, order = 1),
            )),
        )
        assertTrue(policy.eligible(ProviderCapability.CATALOG_SEARCH).isEmpty())
        assertTrue(policy.eligible(ProviderCapability.RELEASE_ARTWORK).isEmpty())
    }

    @Test fun enablingArtworkDoesNotAutomaticallyEnableCatalogOfTheSameProvider() {
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(ready(apple, setOf(
                ProviderCapability.CATALOG_SEARCH, ProviderCapability.RELEASE_ARTWORK,
            ))),
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(apple, false, 0)),
                ProviderCapability.RELEASE_ARTWORK to listOf(ProviderChoice(apple, true, 0)),
            ),
        )
        assertTrue(policy.eligible(ProviderCapability.CATALOG_SEARCH).isEmpty())
        assertEquals(listOf(apple), policy.eligible(ProviderCapability.RELEASE_ARTWORK).map { it.key })
    }

    @Test fun preservesPriorityAndIndependenceOfConfiguredServerInstances() {
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(
                ready(nasA, setOf(ProviderCapability.AUDIO_PLAYBACK)),
                ready(nasB, setOf(ProviderCapability.AUDIO_PLAYBACK)),
            ),
            choices = mapOf(ProviderCapability.AUDIO_PLAYBACK to listOf(
                ProviderChoice(nasA, true, order = 20),
                ProviderChoice(nasB, true, order = 10),
            )),
        )
        assertEquals(listOf(nasB, nasA),
            policy.eligible(ProviderCapability.AUDIO_PLAYBACK).map { it.key })
    }

    @Test fun unavailableUnknownOrUnsupportedSourceIsNeverInventedAsFallback() {
        val absent = ProviderKey("not-installed")
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(
                ProviderDescriptor(apple, setOf(ProviderCapability.CATALOG_SEARCH),
                    readiness = ProviderReadiness.NEEDS_CONFIGURATION),
                ready(musicBrainz, setOf(ProviderCapability.IDENTITY)),
            ),
            choices = mapOf(ProviderCapability.CATALOG_SEARCH to listOf(
                ProviderChoice(apple, true, 0),
                ProviderChoice(absent, true, 1),
                ProviderChoice(musicBrainz, true, 2),
            )),
        )
        assertTrue(policy.eligible(ProviderCapability.CATALOG_SEARCH).isEmpty())
    }

    @Test fun switchingOffProviderRejectsResultsFromInflightRequests() {
        val descriptor = ready(apple, setOf(ProviderCapability.RELEASE_ARTWORK))
        fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
            descriptors = listOf(descriptor),
            choices = mapOf(ProviderCapability.RELEASE_ARTWORK to listOf(
                ProviderChoice(apple, enabled, 0),
            )),
        )
        val gate = ProviderPolicyGate(policy(true))
        val ticket = gate.open(ProviderCapability.RELEASE_ARTWORK, apple)
        assertNotNull(ticket)
        assertTrue(gate.accept(ticket!!))

        gate.replace(policy(false))
        assertFalse(gate.accept(ticket))
        assertNull(gate.open(ProviderCapability.RELEASE_ARTWORK, apple))
        assertTrue(gate.ordered(ProviderCapability.RELEASE_ARTWORK).isEmpty())
    }

    @Test fun disablingOneProviderInstancePreservesInflightTicketOfSiblingProvider() {
        val descriptors = listOf(
            ready(apple, setOf(ProviderCapability.RELEASE_ARTWORK)),
            ready(fanart, setOf(ProviderCapability.RELEASE_ARTWORK)),
        )
        fun policy(appleEnabled: Boolean, fanartEnabled: Boolean) = ProviderCapabilityPolicy(
            descriptors = descriptors,
            choices = mapOf(
                ProviderCapability.RELEASE_ARTWORK to listOf(
                    ProviderChoice(apple, appleEnabled, 0),
                    ProviderChoice(fanart, fanartEnabled, 1),
                ),
            ),
        )
        val gate = ProviderPolicyGate(policy(appleEnabled = true, fanartEnabled = true))
        val appleTicket = requireNotNull(gate.open(ProviderCapability.RELEASE_ARTWORK, apple))
        val fanartTicket = requireNotNull(gate.open(ProviderCapability.RELEASE_ARTWORK, fanart))

        var appleCancelled = false
        var fanartCancelled = false
        gate.onRevoke(appleTicket) { appleCancelled = true }
        gate.onRevoke(fanartTicket) { fanartCancelled = true }

        gate.replace(policy(appleEnabled = false, fanartEnabled = true))
        assertFalse(gate.accept(appleTicket))
        assertTrue(appleCancelled)
        assertTrue(gate.accept(fanartTicket))
        assertFalse(fanartCancelled)
    }

    @Test fun changingArtworkPolicyDoesNotCancelUnrelatedAudioRequests() {
        val descriptor = ready(apple, setOf(
            ProviderCapability.RELEASE_ARTWORK, ProviderCapability.AUDIO_PLAYBACK,
        ))
        fun policy(artwork: Boolean) = ProviderCapabilityPolicy(
            descriptors = listOf(descriptor),
            choices = mapOf(
                ProviderCapability.RELEASE_ARTWORK to listOf(ProviderChoice(apple, artwork, 0)),
                ProviderCapability.AUDIO_PLAYBACK to listOf(ProviderChoice(apple, true, 0)),
            ),
        )
        val gate = ProviderPolicyGate(policy(true))
        val audio = gate.open(ProviderCapability.AUDIO_PLAYBACK, apple)
        val artwork = gate.open(ProviderCapability.RELEASE_ARTWORK, apple)
        assertNotNull(audio)
        assertNotNull(artwork)

        gate.replace(policy(false))
        assertTrue(gate.accept(audio!!))
        assertFalse(gate.accept(artwork!!))
    }

    @Test fun distinguishesImplementationUserAuthorizationAndOperationalHealth() {
        val policy = ProviderCapabilityPolicy(
            descriptors = listOf(
                ready(musicBrainz, setOf(ProviderCapability.CATALOG_SEARCH)),
                ready(nasA, setOf(ProviderCapability.AUDIO_PLAYBACK)),
                ProviderDescriptor(
                    ProviderKey("discogs"),
                    setOf(ProviderCapability.EDITION_METADATA),
                    readiness = ProviderReadiness.NEEDS_CONFIGURATION,
                ),
            ),
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(musicBrainz, true, 0)),
                ProviderCapability.AUDIO_PLAYBACK to listOf(ProviderChoice(nasA, true, 0)),
                ProviderCapability.EDITION_METADATA to listOf(
                    ProviderChoice(ProviderKey("discogs"), true, 0),
                ),
            ),
            health = mapOf(
                musicBrainz to ProviderOperationalHealth.UNKNOWN,
                nasA to ProviderOperationalHealth.UNAVAILABLE,
            ),
        )

        val mbStatus = policy.status(ProviderCapability.CATALOG_SEARCH, musicBrainz)
        assertTrue(mbStatus.implemented)
        assertTrue(mbStatus.prerequisitesMet)
        assertTrue(mbStatus.userAuthorized)
        assertEquals(ProviderOperationalHealth.UNKNOWN, mbStatus.operationalHealth)
        assertTrue(mbStatus.effectiveEligible)

        val nasStatus = policy.status(ProviderCapability.AUDIO_PLAYBACK, nasA)
        assertTrue(nasStatus.implemented)
        assertTrue(nasStatus.prerequisitesMet)
        assertTrue(nasStatus.userAuthorized)
        assertEquals(ProviderOperationalHealth.UNAVAILABLE, nasStatus.operationalHealth)
        assertFalse(nasStatus.effectiveEligible)
        assertTrue(policy.eligible(ProviderCapability.AUDIO_PLAYBACK).isEmpty())

        val discogsStatus = policy.status(
            ProviderCapability.EDITION_METADATA, ProviderKey("discogs"),
        )
        assertTrue(discogsStatus.implemented)
        assertFalse(discogsStatus.prerequisitesMet)
        assertTrue(discogsStatus.userAuthorized)
        assertFalse(discogsStatus.effectiveEligible)
    }

    @Test fun musicBrainzCommunityIndexRequiresSeparateConfigurationAndOptIn() {
        val required = musicBrainzIndexGenreDiscoveryCapabilities()
        assertEquals(setOf(
            ProviderCapability.COMMUNITY_DISCOVERY,
            ProviderCapability.CATALOG_SEARCH,
        ), required.map { it.first }.toSet())
        assertEquals(setOf(musicBrainz), required.map { it.second }.toSet())

        val inventory = ProviderCapabilityRegistry.inventory()
        val indexEntry = inventory.single {
            it.key == BuiltInProviderKeys.MUSICBRAINZ &&
                it.capability == ProviderCapability.COMMUNITY_DISCOVERY
        }
        assertEquals(ProviderReadiness.NEEDS_CONFIGURATION, indexEntry.readiness)
        val configuredDescriptors = ProviderCapabilityRegistry.descriptorsFrom(
            ProviderCapabilityRegistry.inventory(musicBrainzIndexConfigured = true),
        )
        val configuredGate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = configuredDescriptors,
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(musicBrainz, true, 0)),
                ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(musicBrainz, false, 0)),
            ),
        ))
        assertNull(acquireMusicBrainzIndexGenreDiscoveryLease(configuredGate))
        val admittedGate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = configuredDescriptors,
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(musicBrainz, true, 0)),
                ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(musicBrainz, true, 0)),
            ),
        ))
        assertNotNull(acquireMusicBrainzIndexGenreDiscoveryLease(admittedGate))

        val descriptor = ProviderDescriptor(
            musicBrainz,
            setOf(ProviderCapability.CATALOG_SEARCH, ProviderCapability.COMMUNITY_DISCOVERY),
            readiness = ProviderReadiness.NOT_IMPLEMENTED,
            capabilityReadiness = mapOf(
                ProviderCapability.CATALOG_SEARCH to ProviderReadiness.READY,
                ProviderCapability.COMMUNITY_DISCOVERY to ProviderReadiness.NOT_IMPLEMENTED,
            ),
        )
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = listOf(descriptor),
            choices = mapOf(
                ProviderCapability.CATALOG_SEARCH to listOf(ProviderChoice(musicBrainz, true, 0)),
                ProviderCapability.COMMUNITY_DISCOVERY to listOf(ProviderChoice(musicBrainz, true, 0)),
            ),
        ))
        assertNotNull(gate.open(ProviderCapability.CATALOG_SEARCH, musicBrainz))
        assertNull(gate.open(ProviderCapability.COMMUNITY_DISCOVERY, musicBrainz))
        assertNull(acquireMusicBrainzIndexGenreDiscoveryLease(gate))
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateProviderInstanceRegistrationIsRejected() {
        ProviderCapabilityPolicy(
            descriptors = listOf(
                ready(nasA, setOf(ProviderCapability.AUDIO_PLAYBACK)),
                ready(nasA, setOf(ProviderCapability.AUDIO_PLAYBACK)),
            ),
        )
    }

    @Test fun suspendedDiscogsCatalogCannotBeEnabledBySavedChoiceOrTokenRefresh() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val capabilities = listOf(ProviderCapability.CATALOG_SEARCH, ProviderCapability.EDITORIAL_DISCOGRAPHY)
        val choices = capabilities.associateWith {
            listOf(ProviderChoice(discogs,true,0),ProviderChoice(musicBrainz,true,1),
                ProviderChoice(apple,true,2))
        } + mapOf(ProviderCapability.EDITION_METADATA to listOf(ProviderChoice(discogs,true,0)))
        fun policy(token: Boolean): ProviderCapabilityPolicy {
            val inventory = ProviderCapabilityRegistry.inventory(
                itunesImplemented=true,discogsImplemented=true,discogsTokenConfigured=token)
            for (capability in capabilities) {
                val row=inventory.single { it.key==discogs && it.capability==capability }
                assertEquals(ProviderReadiness.BLOCKED,row.readiness)
                assertFalse(row.supportsReordering)
            }
            return ProviderCapabilityPolicy(ProviderCapabilityRegistry.descriptorsFrom(inventory),choices)
        }
        val gate=ProviderPolicyGate(policy(false))
        for (capability in capabilities) {
            assertNull(gate.open(capability,discogs))
            assertEquals(listOf(musicBrainz,apple),gate.ordered(capability).map { it.key })
        }
        assertNull(gate.open(ProviderCapability.EDITION_METADATA,discogs))
        gate.replace(policy(true))
        for (capability in capabilities) assertNull(gate.open(capability,discogs))
        assertNull(gate.open(ProviderCapability.EDITION_METADATA,discogs))
        val inventory=ProviderCapabilityRegistry.inventory(discogsImplemented=true,discogsTokenConfigured=true)
        assertEquals(3,inventory.count { it.key==discogs })
        assertTrue(inventory.filter { it.key==discogs }.all { it.readiness==ProviderReadiness.BLOCKED })
        assertEquals(inventory.filterNot { it.key==discogs },ProviderCapabilityRegistry.visibleInventory(inventory))
    }

    @Test fun suspensionRevokesAllExistingDiscogsTickets() {
        val discogs=BuiltInProviderKeys.DISCOGS
        val caps=setOf(ProviderCapability.CATALOG_SEARCH,ProviderCapability.EDITORIAL_DISCOGRAPHY,
            ProviderCapability.EDITION_METADATA)
        val choices=caps.associateWith { listOf(ProviderChoice(discogs,true,0)) }
        val gate=ProviderPolicyGate(ProviderCapabilityPolicy(listOf(ready(discogs,caps)),choices))
        val old=caps.associateWith { requireNotNull(gate.open(it,discogs)) }
        var cancellations=0
        gate.onRevoke(old.getValue(ProviderCapability.CATALOG_SEARCH)) { cancellations++ }
        gate.onRevoke(old.getValue(ProviderCapability.EDITORIAL_DISCOGRAPHY)) { cancellations++ }
        gate.onRevoke(old.getValue(ProviderCapability.EDITION_METADATA)) { cancellations++ }
        gate.replace(ProviderCapabilityPolicy(ProviderCapabilityRegistry.descriptorsFrom(
            ProviderCapabilityRegistry.inventory(discogsImplemented=true,discogsTokenConfigured=true)),choices))
        assertEquals(3,cancellations)
        assertFalse(gate.accept(old.getValue(ProviderCapability.CATALOG_SEARCH)))
        assertFalse(gate.accept(old.getValue(ProviderCapability.EDITORIAL_DISCOGRAPHY)))
        assertFalse(gate.accept(old.getValue(ProviderCapability.EDITION_METADATA)))
        // Never silently opt the user into another provider on suspension.
        assertTrue(gate.ordered(ProviderCapability.CATALOG_SEARCH).isEmpty())
        assertTrue(gate.ordered(ProviderCapability.EDITORIAL_DISCOGRAPHY).isEmpty())
    }

}
