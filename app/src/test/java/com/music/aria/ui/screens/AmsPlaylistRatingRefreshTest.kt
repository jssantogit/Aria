package com.music.aria.ui.screens

import com.music.aria.data.providers.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmsPlaylistRatingRefreshTest {
    private val capability = ProviderCapability.EDITORIAL_DISCOGRAPHY
    private val key = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private fun policy(enabled: Boolean) = ProviderCapabilityPolicy(
        listOf(ProviderDescriptor(key, setOf(capability), ProviderReadiness.READY)),
        mapOf(capability to listOf(ProviderChoice(key, enabled, 0))),
    )

    @Test fun negativeRefreshIsCoalescedButDifferentGenresAndRatingOnlyAreIndependent() = runBlocking {
        val owner = ProviderPolicyGate(policy(true))
        var now = 0L
        val refresh = AmsPlaylistRatingRefresh { now }
        val start = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val visited = mutableListOf<String?>()
        val first = async {
            refresh.refresh(owner, { owner }, "br", "k-pop") {
                visited += "k-pop"
                start.complete(Unit)
                finish.await()
            }
        }
        start.await()
        val second = async {
            refresh.refresh(owner, { owner }, "br", "k-pop") { error("duplicate refresh") }
        }
        finish.complete(Unit)
        first.await()
        second.await()
        refresh.refresh(owner, { owner }, "br", "rock") { visited += "rock" }
        refresh.refresh(owner, { owner }, "br", null) { visited += null }
        now = 299_999
        refresh.refresh(owner, { owner }, "br", "k-pop") { error("negative cache expired early") }
        now++
        refresh.refresh(owner, { owner }, "br", "k-pop") { visited += "k-pop" }
        assertEquals(listOf("k-pop", "rock", null, "k-pop"), visited)
    }

    @Test fun revokedLeaseCancelsReadAndCannotNegativelyCacheAReplacementGeneration() = runBlocking {
        val owner = ProviderPolicyGate(policy(true))
        val refresh = AmsPlaylistRatingRefresh { 0L }
        val start = CompletableDeferred<Unit>()
        var interrupted = false
        val first = async {
            refresh.refresh(owner, { owner }, "br", "k-pop") { current ->
                assertTrue(current())
                start.complete(Unit)
                try { awaitCancellation() } finally { interrupted = !current() }
            }
        }
        start.await()
        owner.replace(policy(false))
        first.await()
        assertTrue(interrupted)
        refresh.refresh(owner, { owner }, "br", "k-pop") { error("denied lease ran") }
        owner.replace(policy(true))
        var reopened = false
        refresh.refresh(owner, { owner }, "br", "k-pop") { current -> reopened = current() }
        assertTrue(reopened)
    }
}
