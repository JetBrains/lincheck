// Helpers shared by the connection-pool tests of httpcore5 5.5.
// The tests live in the pool's package to reach the package-private constructors that take a Clock.
package org.apache.hc.core5.pool

import org.apache.hc.core5.concurrent.FutureCallback
import org.apache.hc.core5.io.CloseMode
import org.apache.hc.core5.io.ModalCloseable
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue

/** A connection that does nothing; the pools only need something to close. */
class Conn : ModalCloseable {
    override fun close(closeMode: CloseMode) {}
    override fun close() {}
}

/** A clock that never moves: no entry ever expires and no deadline passes. */
class ZeroClock : Clock() {
    override fun getZone(): ZoneId = throw UnsupportedOperationException()
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = Instant.ofEpochMilli(0)
    override fun millis(): Long = 0L
}

class NoopDisposal : DisposalCallback<Conn> {
    override fun execute(closeable: Conn, closeMode: CloseMode) {}
}

/**
 * Lease callback that plays the pool's client: it opens a connection on a fresh entry (as `HttpAsyncRequester`
 * does) and keeps every entry it receives in [held], from where `releaseOne` hands it back to the pool.
 * The callback runs in whichever thread completes the lease, so a hand-off by `release` is seen as well.
 */
class HoldingCallback : FutureCallback<PoolEntry<String, Conn>> {
    val held = ConcurrentLinkedQueue<PoolEntry<String, Conn>>()
    override fun completed(result: PoolEntry<String, Conn>) {
        if (!result.hasConnection()) result.assignConnection(Conn())
        held.add(result)
    }
    override fun failed(ex: Exception) {}
    override fun cancelled() {}
}

const val ROUTE = "route"
