package com.music.aria

import com.music.aria.data.providers.BuiltInProviderDescriptors
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ProviderReadLeaseTest {
    private val mb = BuiltInProviderKeys.MUSICBRAINZ
    private val apple = BuiltInProviderKeys.ITUNES
    private val both = listOf(
        ProviderCapability.EDITORIAL_DISCOGRAPHY to mb,
        ProviderCapability.EDITORIAL_DISCOGRAPHY to apple,
    )
    private fun policy(mbEnabled: Boolean = true, appleEnabled: Boolean = true,
        appleFirst: Boolean = false,
    ) = ProviderCapabilityPolicy(
        listOf(BuiltInProviderDescriptors.musicBrainz(ProviderReadiness.READY),
            BuiltInProviderDescriptors.itunes(ProviderReadiness.READY)),
        mapOf(ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
            ProviderChoice(mb, mbEnabled, if (appleFirst) 1 else 0),
            ProviderChoice(apple, appleEnabled, if (appleFirst) 0 else 1),
        )),
    )

    @Test fun noCompositeReadIsAllowedWhenEitherEvidenceSourceIsDisabled() {
        assertNull(ProviderReadLease.acquire(ProviderPolicyGate(policy(mbEnabled = false)), both))
        assertNull(ProviderReadLease.acquire(ProviderPolicyGate(policy(appleEnabled = false)), both))
        assertNull(ProviderReadLease.acquire(null, both))
        assertNull(ProviderReadLease.acquire(ProviderPolicyGate(policy()), emptyList()))
    }

    @Test fun revokingEitherEvidenceSourceCancelsTheJob() {
        for (revokeMb in listOf(true, false)) {
            val gate = ProviderPolicyGate(policy())
            val lease = ProviderReadLease.acquire(gate, both)!!
            val job = Job()
            val unregister = lease.cancelJobOnRevoke(job)
            gate.replace(policy(mbEnabled = !revokeMb, appleEnabled = revokeMb))
            assertFalse(lease.isCurrent())
            assertTrue(job.isCancelled)
            unregister()
        }
    }

    private fun queuePolicy(sourceEnabled:Boolean=true,downloadEnabled:Boolean=true) : ProviderCapabilityPolicy {
        val source=ProviderKey("itunes")
        val download=ProviderKey("soulseek")
        return ProviderCapabilityPolicy(
            listOf(
                com.music.aria.data.providers.ProviderDescriptor(source,
                    setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY),ProviderReadiness.READY),
                com.music.aria.data.providers.ProviderDescriptor(download,
                    setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY),
            ),
            mapOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(ProviderChoice(source,sourceEnabled,0)),
                ProviderCapability.DOWNLOAD to listOf(ProviderChoice(download,downloadEnabled,0)),
            ),
        )
    }

    @Test fun compositeCommitHoldsBothTicketsAgainstConcurrentRevocation() {
        val source=ProviderKey("itunes")
        val download=ProviderKey("soulseek")
        val gate=ProviderPolicyGate(queuePolicy())
        val sourceLease=ProviderReadLease.acquire(gate,listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to source))!!
        val downloadLease=ProviderReadLease.acquire(gate,listOf(
            ProviderCapability.DOWNLOAD to download))!!
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val revoked=CountDownLatch(1)
        val committed=AtomicBoolean(false)
        val worker=Thread {
            committed.set(sourceLease.commitWith(downloadLease) {
                entered.countDown()
                release.await(2,TimeUnit.SECONDS)
                true
            })
        }
        val revoker=Thread {
            entered.await(2,TimeUnit.SECONDS)
            gate.replace(queuePolicy(sourceEnabled=false))
            revoked.countDown()
        }
        worker.start()
        assertTrue(entered.await(2,TimeUnit.SECONDS))
        revoker.start()
        // replace() must wait until the synchronous queue-admission block exits.
        assertFalse(revoked.await(50,TimeUnit.MILLISECONDS))
        release.countDown()
        worker.join(2_000)
        revoker.join(2_000)
        assertTrue(committed.get())
        assertTrue(revoked.await(1,TimeUnit.SECONDS))
        assertFalse(sourceLease.isCurrent())
        assertTrue(downloadLease.isCurrent())
    }

    @Test fun compositeCommitRejectsTicketsFromDifferentGates() {
        val source=ProviderKey("itunes")
        val download=ProviderKey("soulseek")
        val sourceGate=ProviderPolicyGate(queuePolicy())
        val downloadGate=ProviderPolicyGate(queuePolicy())
        val sourceLease=ProviderReadLease.acquire(sourceGate,listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to source))!!
        val downloadLease=ProviderReadLease.acquire(downloadGate,listOf(
            ProviderCapability.DOWNLOAD to download))!!
        var invoked=false
        assertFalse(sourceLease.commitWith(downloadLease) { invoked=true; true })
        assertFalse(invoked)
    }

    @Test fun reorderingEligibleSourcesPreservesTheirTickets() {
        val gate = ProviderPolicyGate(policy())
        val lease = ProviderReadLease.acquire(gate, both)!!
        val job = Job()
        val unregister = lease.cancelJobOnRevoke(job)
        gate.replace(policy(appleFirst = true))
        assertTrue(lease.isCurrent())
        assertTrue(job.isActive)
        unregister()
        job.cancel()
    }
}
