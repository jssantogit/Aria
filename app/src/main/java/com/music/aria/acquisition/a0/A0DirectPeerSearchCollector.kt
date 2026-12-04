package com.music.aria.acquisition.a0

import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dispatches already accepted inbound Soulseek P sockets concurrently.
 * Slow peers never block ServerSocket.accept() or the authenticated server
 * reader. All sockets are tracked for deterministic teardown before P/F.
 */
internal class A0DirectPeerSearchCollector(
    private val admit: (Socket) -> Boolean = { true },
    private val release: (Socket) -> Unit = {},
    private val process: (Socket) -> Unit
) {
    private val closed = AtomicBoolean(false)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    // Match the indirect P channel's bounded 12 workers + 128 queued offers.
    // Inbound direct peers must not be starved by the former 8 + 96 budget.
    private val workers = A0PeerSearchWorkers(queueCapacity = 128, parallelism = 12)

    /** Owns the socket even when the queue is full or the search is closing. */
    fun offer(socket: Socket): Boolean {
        if (closed.get()) {
            runCatching { socket.close() }
            return false
        }
        if (!admit(socket)) {
            runCatching { socket.close() }
            return false
        }
        sockets.add(socket)
        // Teardown may have taken its snapshot between the initial closed
        // check and registration. Reject and close a late socket ourselves.
        if (closed.get()) {
            finish(socket)
            return false
        }
        val accepted = workers.submit {
            try {
                if (!closed.get()) process(socket)
            } finally {
                finish(socket)
            }
        }
        if (!accepted) {
            finish(socket)
        }
        return accepted
    }

    /** Close before releasing; cancelled queued work may never execute its finally. */
    private fun finish(socket: Socket) {
        runCatching { socket.close() }
        if (sockets.remove(socket)) release(socket)
    }

    /** Interrupt any in-flight reads before joining the P worker pool. */
    fun closeSockets() {
        closed.set(true)
        // ConcurrentHashMap's weakly consistent traversal is safe while
        // workers remove sockets. A toList() size/first fast path can race
        // with the last removal and throw NoSuchElementException.
        sockets.forEach(::finish)
    }

    fun stop(timeoutMillis: Long): Boolean {
        closeSockets()
        return workers.stop(timeoutMillis)
    }

    fun cancel() {
        closeSockets()
        workers.cancel()
    }

    fun workerSnapshot():A0PeerSearchWorkers.Stats = workers.snapshot()
}
