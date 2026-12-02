package com.music.aria.acquisition.a0

import java.util.concurrent.atomic.AtomicBoolean

/**
 * A request authorization is a one-way capability: once cancellation,
 * logout, opt-out, network restriction or a failed validity read is observed,
 * later restoration cannot revive the old request.
 *
 * The predicate may be consulted from transport callbacks on other threads.
 * It must therefore be cheap and nonblocking; durable/catalog reads belong
 * at their own explicit checkpoints, not inside this fence.
 */
internal class A0RequestValidityFence(
    private val valid:()->Boolean,
) {
    private val revoked=AtomicBoolean(false)

    fun isCurrent():Boolean {
        if(revoked.get())return false
        val current=try { valid() }catch(_:Exception) { false }
        if(!current)revoked.set(true)
        return !revoked.get()
    }
}
