package com.music.aria

import com.music.aria.data.providers.*
import com.music.aria.ui.providerOverflowAdmission
import org.junit.Assert.*
import org.junit.Test

class ProviderOverflowAdmissionTest {
    private val provider = BuiltInProviderKeys.ITUNES
    private val capability = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        listOf(BuiltInProviderDescriptors.itunes(ProviderReadiness.READY)),
        mapOf(capability to listOf(ProviderChoice(provider, enabled, 0))),
    )
    @Test fun originalMenuCannotSurviveRouteChangeDisposalOrLeaseRevocation() {
        val gate = ProviderPolicyGate(policy(true))
        val ticket = requireNotNull(gate.open(capability, provider))
        var route = "itunes:br:album:123"
        var mounted = true
        val action = providerOverflowAdmission(route, { route }, { mounted }) { gate.accept(ticket) }
        assertTrue(action())
        route = "itunes:br:album:456"
        assertFalse(action())
        route = "itunes:br:album:123"
        assertTrue(action())
        mounted = false
        assertFalse(action())
        mounted = true
        gate.replace(policy(false))
        assertFalse(action())
        gate.replace(policy(true))
        assertFalse(action())
    }
}
