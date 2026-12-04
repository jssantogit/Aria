package com.music.aria.acquisition.a0

import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoulseekActiveSessionPolicyTest {
    private val soulseek = ProviderKey("soulseek")
    private val other = ProviderKey("other-download")
    private fun policy(soulseekEnabled: Boolean, otherEnabled: Boolean = true) =
        ProviderCapabilityPolicy(
            descriptors = listOf(soulseek, other).map {
                ProviderDescriptor(it, setOf(ProviderCapability.DOWNLOAD), ProviderReadiness.READY)
            },
            choices = mapOf(ProviderCapability.DOWNLOAD to listOf(
                ProviderChoice(soulseek, soulseekEnabled, 0),
                ProviderChoice(other, otherEnabled, 1),
            )),
        )

    @After fun cleanUp() { SoulseekActiveSession.bindDownloadPermission(null) }

    @Test fun queuedAutomaticGenerationCannotBeRestoredByReenable() {
        val gate = ProviderPolicyGate(policy(true))
        val original = requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
        assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(original))
        val socket = Socket()
        val listener = ServerSocket(0)
        try {
            assertTrue(SoulseekActiveSession.register(socket, original))
            assertTrue(SoulseekActiveSession.registerListener(listener, original))
            val active = A0ServerAssociatedTransfer()
            assertTrue(SoulseekActiveSession.registerAutoTransfer(active, original))
            gate.replace(policy(false))
            assertTrue(socket.isClosed)
            assertTrue(listener.isClosed)
            assertFalse(SoulseekActiveSession.isDownloadSessionCurrent(original))
            assertFalse(SoulseekActiveSession.registerAutoTransfer(A0ServerAssociatedTransfer(), original))
            gate.replace(policy(true))
            val fresh = requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
            assertTrue(fresh != original)
            assertFalse(SoulseekActiveSession.isDownloadSessionCurrent(original))
            assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(fresh))
            var committed = false
            try {
                SoulseekActiveSession.commitIfCurrent(original) { committed = true }
            } catch (_: java.io.IOException) { }
            assertFalse(committed)
        } finally {
            socket.close()
            listener.close()
        }
    }

    @Test fun queueCommitFenceRequiresTheCurrentBoundDownloadTicket() {
        val gate=ProviderPolicyGate(policy(true))
        val generation=requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
        assertTrue(SoulseekActiveSession.commitIfCurrentResult(generation){true})
        var invoked=false
        assertFalse(SoulseekActiveSession.commitIfCurrentResult(generation+1){invoked=true;true})
        assertFalse(invoked)
        gate.replace(policy(false))
        assertFalse(SoulseekActiveSession.commitIfCurrentResult(generation){invoked=true;true})
        assertFalse(invoked)
    }

    @Test fun expectedGenerationCannotBeSilentlyReboundAfterRevocation() {
        val gate=ProviderPolicyGate(policy(true))
        val original=requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
        assertTrue(SoulseekActiveSession.admitAutoSession(gate,original)==original)
        assertTrue(SoulseekActiveSession.admitAutoSession(gate,original+1)==null)
        assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(original))
        gate.replace(policy(false))
        gate.replace(policy(true))
        assertTrue(SoulseekActiveSession.admitAutoSession(gate,original)==null)
        val fresh=requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
        assertTrue(fresh!=original)
        assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(fresh))
        assertFalse(SoulseekActiveSession.isDownloadSessionCurrent(original))
    }

    @Test fun changingSavedCredentialsClosesOldTransportBeforeReadinessRefresh() {
        val gate = ProviderPolicyGate(policy(true))
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
        val oldSocket = Socket()
        val generation = SoulseekActiveSession.generation()
        assertTrue(SoulseekActiveSession.register(oldSocket, generation))
        var readinessRefreshed = false

        SoulseekActiveSession.onCredentialsChanged(configured = false) { configured ->
            assertFalse(configured)
            assertTrue(oldSocket.isClosed)
            assertFalse(SoulseekActiveSession.isCurrent(generation))
            val lateSocket = Socket()
            assertFalse(SoulseekActiveSession.register(
                lateSocket, SoulseekActiveSession.generation()))
            assertTrue(lateSocket.isClosed)
            readinessRefreshed = true
            true
        }
        assertTrue(readinessRefreshed)
    }

    @Test fun credentialSaveRefreshesReadinessWithoutReusingPriorTicket() {
        val gate = ProviderPolicyGate(policy(true))
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
        val former = SoulseekActiveSession.generation()
        var refreshed = false
        SoulseekActiveSession.onCredentialsChanged(configured = true) { configured ->
            assertTrue(configured)
            assertFalse(SoulseekActiveSession.isCurrent(former))
            refreshed = true
            true
        }
        assertTrue(refreshed)
        // A fresh manual-search admission must explicitly bind a new ticket.
        val lateSocket = Socket()
        assertFalse(SoulseekActiveSession.register(
            lateSocket, SoulseekActiveSession.generation()))
        assertTrue(lateSocket.isClosed)
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
    }

    @Test fun manualPilotMustBindDownloadBeforeAnySocketOrSearch() {
        val denied = ProviderPolicyGate(policy(false))
        assertTrue(SoulseekActiveSession.admitManualSession(denied) == null)
        val premature = Socket()
        assertFalse(SoulseekActiveSession.register(
            premature, SoulseekActiveSession.generation()))
        assertTrue(premature.isClosed)
        assertTrue(SoulseekActiveSession.admitManualSession(null) == null)

        val allowed = ProviderPolicyGate(policy(true))
        val session = SoulseekActiveSession.admitManualSession(allowed)
        assertTrue(session != null)
        val socket = Socket()
        assertTrue(SoulseekActiveSession.register(socket, requireNotNull(session)))
        allowed.replace(policy(false))
        assertTrue(socket.isClosed)
        assertFalse(SoulseekActiveSession.isCurrent(session))
        assertTrue(SoulseekActiveSession.admitManualSession(allowed) == null)
    }

    @Test fun revocationClosesSearchListenerAndDirectAndIndirectPeerSockets() {
        val gate = ProviderPolicyGate(policy(true))
        val session = requireNotNull(SoulseekActiveSession.admitManualSession(gate))
        val listener = ServerSocket(0)
        val direct = Socket()
        val indirect = Socket()
        try {
            assertTrue(SoulseekActiveSession.registerListener(listener, session))
            assertTrue(SoulseekActiveSession.register(direct, session))
            assertTrue(SoulseekActiveSession.register(indirect, session))
            gate.replace(policy(false))
            assertTrue(listener.isClosed)
            assertTrue(direct.isClosed)
            assertTrue(indirect.isClosed)
            assertFalse(SoulseekActiveSession.isCurrent(session))
            val lateListener = ServerSocket(0)
            assertFalse(SoulseekActiveSession.registerListener(
                lateListener, SoulseekActiveSession.generation()))
            assertTrue(lateListener.isClosed)
        } finally {
            listener.close()
            direct.close()
            indirect.close()
        }
    }

    @Test fun revokingUnrelatedDownloadProviderDoesNotCloseSoulseekListener() {
        val gate = ProviderPolicyGate(policy(true, true))
        val session = requireNotNull(SoulseekActiveSession.admitManualSession(gate))
        val listener = ServerSocket(0)
        try {
            assertTrue(SoulseekActiveSession.registerListener(listener, session))
            gate.replace(policy(true, false))
            assertFalse(listener.isClosed)
            assertTrue(SoulseekActiveSession.isCurrent(session))
        } finally {
            SoulseekActiveSession.detachListener(listener)
            listener.close()
        }
    }

    @Test fun revokingCanonicalDownloadClosesActiveSoulseekSocketImmediately() {
        val gate = ProviderPolicyGate(policy(true))
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
        val socket = Socket()
        val generation = SoulseekActiveSession.generation()
        assertTrue(SoulseekActiveSession.register(socket, generation))
        gate.replace(policy(false))
        assertTrue(socket.isClosed)
        assertFalse(SoulseekActiveSession.isCurrent(generation))
        assertFalse(SoulseekActiveSession.bindDownloadPermission(gate))
    }

    @Test fun revokedCapabilityCannotRegisterNewPeerSocketOrCommitNewFile() {
        val gate = ProviderPolicyGate(policy(true))
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
        val former = SoulseekActiveSession.generation()
        gate.replace(policy(false))
        val lateSocket = Socket()
        assertFalse(SoulseekActiveSession.register(
            lateSocket, SoulseekActiveSession.generation()))
        assertTrue(lateSocket.isClosed)
        var published = false
        try {
            SoulseekActiveSession.commitIfCurrent(
                SoulseekActiveSession.generation()) { published = true }
        } catch (_: java.io.IOException) { }
        assertFalse(published)
        assertFalse(SoulseekActiveSession.isCurrent(former))
    }

    @Test fun revokingSiblingDownloaderDoesNotCloseSoulseekSocket() {
        val gate = ProviderPolicyGate(policy(true, true))
        assertTrue(SoulseekActiveSession.bindDownloadPermission(gate))
        val socket = Socket()
        val generation = SoulseekActiveSession.generation()
        assertTrue(SoulseekActiveSession.register(socket, generation))
        gate.replace(policy(true, false))
        assertFalse(socket.isClosed)
        assertTrue(SoulseekActiveSession.isCurrent(generation))
    }
    @Test fun generationOnlyObservationDoesNotAcquireTransportMonitor() {
        val generation=SoulseekActiveSession.generation()
        val holderEntered=CountDownLatch(1)
        val releaseHolder=CountDownLatch(1)
        val holder=Thread {
            synchronized(SoulseekActiveSession) {
                holderEntered.countDown()
                releaseHolder.await(3,TimeUnit.SECONDS)
            }
        }
        holder.start()
        assertTrue(holderEntered.await(2,TimeUnit.SECONDS))

        val observerStarted=CountDownLatch(1)
        val observed=AtomicBoolean(false)
        val observer=Thread {
            observerStarted.countDown()
            observed.set(SoulseekActiveSession.isCurrent(generation))
        }
        observer.start()
        try {
            assertTrue(observerStarted.await(2,TimeUnit.SECONDS))
            observer.join(500)
            assertFalse("Generation-only observation blocked on the transport monitor",observer.isAlive)
            assertTrue(observed.get())
        } finally {
            releaseHolder.countDown()
            observer.join(2_000)
            holder.join(2_000)
        }
    }

}
