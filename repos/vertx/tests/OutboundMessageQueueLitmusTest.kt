// vert.x 5.2.3 — io.vertx.core.internal.concurrent.OutboundMessageQueue over
// io.vertx.core.streams.impl.MessagePassingQueue.MpSc ("multiple producer / single consumer"): the queue behind
// VertxConnection.writeToChannel, i.e. socket writes issued from any thread and drained by the event loop.
//
// Threading contract taken from the sources: write() branches on consumer.inThread() and has an explicit path
// for callers that are not the event loop (MessagePassingQueue.add + consumer.execute(this::drain));
// close() and tryDrain() assert consumer.inThread(); isWritable() "can be called from any thread".
// handleDispose(): "Release a message, this is called when the queue has been closed and message resource cleanup."
//
// The suspicious state is MessagePassingQueue.overflow, a plain field written by the producer that wins
// wipCompareAndSet(0, 1) (MessagePassingQueue.java:193-194), whose visibility "is ensured with the ownership flag"
// (comment at lines 127-133); MessagePassingQueue.clear() reads it without owning the queue (line 325).
//
// The checks are assertions over the outcomes of two litmus programs (not linearizability): every message
// handed to write() must reach the consumer (test) or handleDispose exactly once, and nothing else may.
import io.vertx.core.internal.EventExecutor
import io.vertx.core.internal.concurrent.OutboundMessageQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

/**
 * The event loop of a litmus program: [loopThread] is "the event-loop thread"; tasks handed over by other
 * threads are queued and run by the event-loop thread in [runPending], as an event loop would.
 */
class LoopExecutor(private val loopThread: Thread?) : EventExecutor {
    private val tasks = ConcurrentLinkedQueue<Runnable>()

    override fun inThread(): Boolean = Thread.currentThread() === loopThread

    override fun execute(command: Runnable) {
        tasks.add(command)
    }

    fun runPending() {
        while (true) {
            val task = tasks.poll() ?: return
            task.run()
        }
    }
}

/** A queue of String messages that records what happened to every message. */
class RecordingQueue(private val loop: LoopExecutor) : OutboundMessageQueue<String>(loop) {
    private val written = ArrayList<String?>()          // test(): called by the event-loop thread only
    private val disposedByLoop = ArrayList<String?>()   // handleDispose() on the event-loop thread
    private val disposedByWriter = ArrayList<String?>() // handleDispose() on the (single) writer thread

    override fun test(msg: String?): Boolean {
        written.add(msg)
        return true
    }

    override fun handleDispose(msg: String?) {
        if (loop.inThread()) disposedByLoop.add(msg) else disposedByWriter.add(msg)
    }

    private fun show(list: ArrayList<String?>): String {
        var s = "["
        for (i in 0 until list.size) {
            if (i > 0) s += ","
            s += list[i]
        }
        return "$s]"
    }

    /** Read by the event-loop thread after the writer thread has been joined. */
    fun outcome(): String =
        "written=${show(written)} disposedByLoop=${show(disposedByLoop)} disposedByWriter=${show(disposedByWriter)}"
}

const val WRITE_AB = "written=[a,b] disposedByLoop=[] disposedByWriter=[]"
const val WRITE_BA = "written=[b,a] disposedByLoop=[] disposedByWriter=[]"

/**
 * The event loop writes "b" while another thread writes "a"; the event loop then runs the drain task the
 * other thread may have scheduled. Both messages must reach the consumer, each once.
 */
fun writeVsWrite(): String {
    val loop = LoopExecutor(Thread.currentThread())
    val queue = RecordingQueue(loop)
    val writer = thread { queue.write("a") }
    queue.write("b")
    loop.runPending()
    writer.join()
    loop.runPending()
    return queue.outcome()
}

const val CLOSE_DISPOSED_BY_LOOP = "written=[] disposedByLoop=[m] disposedByWriter=[]"
const val CLOSE_DISPOSED_BY_WRITER = "written=[] disposedByLoop=[] disposedByWriter=[m]"

/**
 * The event loop closes the queue while another thread writes "m"; the event loop then runs the drain task
 * the writer may have scheduled. The message must be disposed exactly once: by close() (it was queued), or by
 * the writer (it saw the queue closed).
 */
fun closeVsWrite(): String {
    val loop = LoopExecutor(Thread.currentThread())
    val queue = RecordingQueue(loop)
    val writer = thread { queue.write("m") }
    queue.close()
    writer.join()
    loop.runPending()
    return queue.outcome()
}

class OutboundMessageQueueLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("writeVsWrite", model, problems, 20_000, { writeVsWrite() }, { it == WRITE_AB || it == WRITE_BA })
        litmus(
            "closeVsWrite", model, problems, 20_000, { closeVsWrite() },
            { it == CLOSE_DISPOSED_BY_LOOP || it == CLOSE_DISPOSED_BY_WRITER }
        )
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        val problems = Problems()
        classicLitmus("writeVsWrite", problems, 10_000) {
            val outcome = writeVsWrite()
            check(outcome == WRITE_AB || outcome == WRITE_BA) { "outcome not allowed: $outcome" }
        }
        classicLitmus("closeVsWrite", problems, 10_000) {
            val outcome = closeVsWrite()
            check(outcome == CLOSE_DISPOSED_BY_LOOP || outcome == CLOSE_DISPOSED_BY_WRITER) { "outcome not allowed: $outcome" }
        }
        problems.failIfAny()
    }

    companion object {
        init {
            // Static initialisers (Netty PlatformDependent, vert.x classes) and every code path once on the
            // plain JVM, before a checker is attached.
            NettyEnv.touch()
            val loop = LoopExecutor(Thread.currentThread())
            val queue = RecordingQueue(loop)
            queue.write("x"); queue.tryDrain(); queue.close(); queue.write("y"); loop.runPending(); queue.outcome()
            val foreign = LoopExecutor(null) // the current thread is not its event loop
            val other = RecordingQueue(foreign)
            other.write("z"); foreign.runPending(); other.outcome()
            println("WARMUP writeVsWrite=${writeVsWrite()} closeVsWrite=${closeVsWrite()}")
        }
    }
}
