// Selenium 4.55.0 (selenium-grid) — org.openqa.selenium.grid.router.ProxyWebsocketsIntoGrid.DirectForwardingListener:
// the Router's browser-to-client WebSocket hand-off. Frames that arrive from the upstream (Node) socket before the
// client-side handshake completes are buffered under a lock; onUpgrade drains the buffer in arrival order and then
// publishes the client channel through a volatile field, after which frames take a lock-free fast path
// (ProxyWebsocketsIntoGrid.java:227-230, 253-273, 285-330). An upstream close or error before the handshake is
// recorded under the lock and surfaced by onUpgrade (lines 332-384).
//
// The JDK WebSocket delivers onBinary/onClose/onError from one thread, in order; onUpgrade runs once, on the Netty
// IO thread. The client channel is a recording fake: a frame "written" to it is logged and released.
// The Node-side twin, ProxyNodeWebsockets.DirectForwardingListener (ProxyNodeWebsockets.java:391-587), is the same
// code plus slot accounting and is not tested separately.
package org.openqa.selenium.grid.router

import io.netty.buffer.ByteBufAllocator
import io.netty.channel.Channel
import io.netty.channel.ChannelConfig
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelId
import io.netty.channel.ChannelMetadata
import io.netty.channel.ChannelPipeline
import io.netty.channel.DefaultChannelPromise
import io.netty.channel.EventLoop
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.util.Attribute
import io.netty.util.AttributeKey
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.ImmediateEventExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openqa.selenium.remote.http.HttpClient
import org.openqa.selenium.remote.http.HttpRequest
import org.openqa.selenium.remote.http.HttpResponse
import org.openqa.selenium.remote.http.WebSocket
import java.io.IOException
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The client side of the hand-off: logs every frame written to it as "1"/"2" (the payload array, by identity),
 * "close" (a close frame) or "?", and releases it as a channel would. Nothing else of the channel is used.
 */
class RecordingChannel(private val b1: ByteArray, private val b2: ByteArray) : Channel {
    private val log = StringBuilder()
    private val future = DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE) // never completes

    override fun writeAndFlush(msg: Any): ChannelFuture {
        synchronized(log) {
            if (log.length > 0) log.append(',')
            if (msg is BinaryWebSocketFrame) {
                val payload = msg.content().array()
                log.append(if (payload === b1) "1" else if (payload === b2) "2" else "?")
            } else if (msg is CloseWebSocketFrame) {
                log.append("close")
            } else {
                log.append('?')
            }
        }
        ReferenceCountUtil.release(msg)
        return future
    }

    fun delivered(): String = synchronized(log) { log.toString() }

    override fun isActive(): Boolean = true
    override fun isOpen(): Boolean = true
    override fun isRegistered(): Boolean = true
    override fun alloc(): ByteBufAllocator = throw UnsupportedOperationException()
    override fun id(): ChannelId = throw UnsupportedOperationException()
    override fun eventLoop(): EventLoop = throw UnsupportedOperationException()
    override fun parent(): Channel = throw UnsupportedOperationException()
    override fun config(): ChannelConfig = throw UnsupportedOperationException()
    override fun metadata(): ChannelMetadata = throw UnsupportedOperationException()
    override fun localAddress(): SocketAddress = throw UnsupportedOperationException()
    override fun remoteAddress(): SocketAddress = throw UnsupportedOperationException()
    override fun closeFuture(): ChannelFuture = throw UnsupportedOperationException()
    override fun unsafe(): Channel.Unsafe = throw UnsupportedOperationException()
    override fun pipeline(): ChannelPipeline = throw UnsupportedOperationException()
    override fun <T> attr(key: AttributeKey<T>): Attribute<T> = throw UnsupportedOperationException()
    override fun <T> hasAttr(key: AttributeKey<T>): Boolean = throw UnsupportedOperationException()
    override fun compareTo(other: Channel): Int = throw UnsupportedOperationException()
}

/** The upstream HTTP client; the listener only closes it. */
class IdleHttpClient : HttpClient {
    override fun openSocket(request: HttpRequest, listener: WebSocket.Listener): WebSocket =
        throw UnsupportedOperationException()
    override fun execute(req: HttpRequest): HttpResponse = throw UnsupportedOperationException()
    override fun close() {}
}

open class HandoffUnderTest {
    private val b1 = byteArrayOf(1)
    private val b2 = byteArrayOf(2)
    private val upstreamError = IOException("upstream gone")
    private val channel = RecordingChannel(b1, b2)
    private val listener = ProxyWebsocketsIntoGrid.DirectForwardingListener(AtomicBoolean(false), IdleHttpClient())

    fun doBinary(i: Int) = listener.onBinary(if (i == 2) b2 else b1)
    fun doClose() = listener.onClose(1000, "")
    fun doError() = listener.onError(upstreamError)
    fun doUpgrade() = listener.onUpgrade(channel)
    fun doDelivered(): String = channel.delivered()

    companion object {
        init {
            Logger.getLogger("").level = Level.OFF
            // Plain byte-array heap buffers (no sun.misc.Unsafe accesses of byte[] as short) and no leak tracking
            // (sampling with a random number, a ReferenceQueue that the GC fills): set before Netty initialises.
            System.setProperty("io.netty.noUnsafe", "true")
            System.setProperty("io.netty.leakDetection.level", "disabled")
            // No byte-array-view VarHandle in HeapByteBufUtil (Netty 4.2): the checkers crash on it (a tool gap).
            System.setProperty("io.netty.varHandle.enabled", "false")
            // Loads and links everything once outside the checkers.
            val early = HandoffUnderTest()
            early.doBinary(1); early.doUpgrade(); early.doBinary(2); early.doClose()
            check(early.doDelivered() == "1,2,close") { early.doDelivered() }
            val late = HandoffUnderTest()
            late.doBinary(1); late.doError(); late.doUpgrade()
            check(late.doDelivered() == "close") { late.doDelivered() }
        }
    }
}

class ForwardingListenerHandoffTest : HandoffUnderTest() {
    @Operation(nonParallelGroup = "upstream") fun onBinary(i: Int) = doBinary(i)
    @Operation(nonParallelGroup = "upstream") fun onClose() = doClose()
    @Operation(nonParallelGroup = "upstream") fun onError() = doError()
    @Operation(nonParallelGroup = "netty") fun onUpgrade() = doUpgrade()
    @Operation fun delivered(): String = doDelivered()

    // Upstream thread: frames then a close (or an error); Netty thread: the handshake completes once.
    // Sequentially the client gets "1,2,close" (handshake before the close) or "close" (buffer dropped on a
    // pre-handshake close, by design: ProxyWebsocketsIntoGrid.java:340-352).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(ForwardingListenerHandoffTest::onBinary, 1)
                        actor(ForwardingListenerHandoffTest::onBinary, 2)
                        actor(ForwardingListenerHandoffTest::onClose)
                    }
                    thread { actor(ForwardingListenerHandoffTest::onUpgrade) }
                }
                post { actor(ForwardingListenerHandoffTest::delivered) }
            }
            addCustomScenario {
                parallel {
                    thread {
                        actor(ForwardingListenerHandoffTest::onBinary, 1)
                        actor(ForwardingListenerHandoffTest::onError)
                    }
                    thread { actor(ForwardingListenerHandoffTest::onUpgrade) }
                }
                post { actor(ForwardingListenerHandoffTest::delivered) }
            }
            addCustomScenario {
                parallel {
                    thread {
                        actor(ForwardingListenerHandoffTest::onBinary, 1)
                        actor(ForwardingListenerHandoffTest::onBinary, 2)
                    }
                    thread { actor(ForwardingListenerHandoffTest::onUpgrade) }
                }
                post { actor(ForwardingListenerHandoffTest::onClose); actor(ForwardingListenerHandoffTest::delivered) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
