package com.music.aria.data.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/**
 * A composite editorial read may depend on several sources. All required
 * capability-instance pairs must remain authorized; authorization of the
 * final publisher never implies authorization of its evidence sources.
 */
internal class ProviderReadLease private constructor(
    private val gate: ProviderPolicyGate,
    private val tickets: List<ProviderRequestTicket>,
) {
    fun isCurrent(): Boolean = tickets.all(gate::accept)

    /** A detached runtime gate cannot authorize an old queued request. */
    fun isCurrentFor(currentGate: ProviderPolicyGate?): Boolean = currentGate === gate && isCurrent()

    /** Atomic, synchronous queue-admission fence across two leases from the same gate. */
    fun commitIfCurrent(action: () -> Boolean): Boolean =
        gate.commitIfCurrent(tickets, action)

    fun commitWith(other: ProviderReadLease, action: () -> Boolean): Boolean {
        if (gate !== other.gate) return false
        return gate.commitIfCurrent((tickets + other.tickets).distinct(), action)
    }

    fun cancelJobOnRevoke(job: Job): () -> Unit {
        val unregister = tickets.map { ticket ->
            gate.onRevoke(ticket) {
                job.cancel(CancellationException("Required provider evidence revoked"))
            }
        }
        return { unregister.forEach { it() } }
    }

    companion object {
        fun acquire(
            gate: ProviderPolicyGate?,
            requirements: List<Pair<ProviderCapability, ProviderKey>>,
        ): ProviderReadLease? {
            if (gate == null || requirements.isEmpty()) return null
            val tickets = requirements.distinct().map { (capability, key) ->
                gate.open(capability, key) ?: return null
            }
            return ProviderReadLease(gate, tickets).takeIf { it.isCurrent() }
        }
    }
}
