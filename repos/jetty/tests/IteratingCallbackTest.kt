// Jetty 12.1.16 — IteratingCallback, the iterate/succeeded/failed/abort state machine behind Jetty's flushers.
// Every transition happens under an AutoLock (a ReentrantLock); the callbacks (process, onSuccess, onFailure,
// onAborted, onCompleted) run outside the lock. The harness models the documented usage: producers queue work
// and call iterate(); process() takes one unit of work, starts an asynchronous sub-task and returns SCHEDULED,
// or returns IDLE when there is no work; the sub-task is completed later by another thread with succeeded() or
// failed(). process() never returns SUCCEEDED, so the callback completes only through abort() or failed().
// Which thread runs a callback and how many times process() is called legitimately depend on the interleaving,
// so the results are the documented guarantees, checked in finish() after the parallel part:
//  - the callbacks are serialized ("always serialized with respect to the execution of process()", etc.);
//  - onAborted() runs once iff abort() returned true; onFailure() and onCompleted() run once iff the callback
//    was aborted or failed, and never otherwise;
//  - an iterate() is never lost: if the callback did not complete, all queued work has been processed.
import org.eclipse.jetty.util.IteratingCallback
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** A failure cause without a stack trace (no native fillInStackTrace inside the checker). */
class TestCause(private val kind: String) : Exception(kind) {
    override fun fillInStackTrace(): Throwable = this
}

class ScriptedIteratingCallback : IteratingCallback() {
    val work = AtomicInteger()          // units of work queued by producers, not yet taken by process()
    val pending = AtomicInteger()       // sub-tasks started by process() and not yet completed
    val aborted = AtomicInteger()       // abort() calls that returned true
    val failed = AtomicInteger()        // failed() calls made for a pending sub-task
    val onAborted = AtomicInteger()
    val onFailure = AtomicInteger()
    val onCompleted = AtomicInteger()
    val overlaps = AtomicInteger()      // callbacks that started while another callback was running
    private val inside = AtomicInteger()

    private inline fun <T> serialized(block: () -> T): T {
        if (inside.getAndIncrement() != 0) overlaps.incrementAndGet()
        try {
            return block()
        } finally {
            inside.decrementAndGet()
        }
    }

    override fun process(): Action = serialized {
        var taken = false
        while (true) {
            val w = work.get()
            if (w == 0) break
            if (work.compareAndSet(w, w - 1)) { taken = true; break }
        }
        if (taken) {
            pending.incrementAndGet()
            Action.SCHEDULED
        } else {
            Action.IDLE
        }
    }

    override fun onSuccess() = serialized { }
    override fun onFailure(cause: Throwable) = serialized { onFailure.incrementAndGet(); Unit }
    override fun onAborted(cause: Throwable) = serialized { onAborted.incrementAndGet(); Unit }
    override fun onCompleted(causeOrNull: Throwable?) = serialized {
        onCompleted.incrementAndGet()
        super.onCompleted(causeOrNull)
    }

    /** Takes one pending sub-task, if any. */
    fun takePending(): Boolean {
        while (true) {
            val p = pending.get()
            if (p == 0) return false
            if (pending.compareAndSet(p, p - 1)) return true
        }
    }
}

class IteratingCallbackTest {
    private val cb = ScriptedIteratingCallback()

    /** A producer queues one unit of work and iterates. */
    @Operation fun offer() {
        cb.work.incrementAndGet()
        cb.iterate()
    }

    /** The pending sub-task, if any, completes successfully. */
    @Operation fun complete(): Boolean {
        if (!cb.takePending()) return false
        cb.succeeded()
        return true
    }

    /** The pending sub-task, if any, fails. */
    @Operation fun fail(): Boolean {
        if (!cb.takePending()) return false
        cb.failed.incrementAndGet()
        cb.failed(TestCause("fail"))
        return true
    }

    @Operation fun abort(): Boolean {
        val result = cb.abort(TestCause("abort"))
        if (result) cb.aborted.incrementAndGet()
        return result
    }

    /** Completes the remaining sub-tasks, then lists the violated guarantees (empty if none). */
    @Operation fun finish(): List<String> {
        while (cb.takePending()) cb.succeeded()
        val violations = ArrayList<String>()
        val ended = cb.aborted.get() > 0 || cb.failed.get() > 0
        if (cb.overlaps.get() != 0) violations.add("callbacks overlapped")
        if (cb.onAborted.get() != cb.aborted.get()) violations.add("onAborted calls != successful aborts")
        if (cb.onFailure.get() != (if (ended) 1 else 0)) violations.add("onFailure calls wrong")
        if (cb.onCompleted.get() != (if (ended) 1 else 0)) violations.add("onCompleted calls wrong")
        if (!ended && cb.work.get() != 0) violations.add("queued work left unprocessed")
        return violations
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            // 1. Two producers: the second iterate() arrives while the first is processing.
            addCustomScenario {
                parallel {
                    thread { actor(IteratingCallbackTest::offer) }
                    thread { actor(IteratingCallbackTest::offer) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
            // 2. The sub-task completes while a producer iterates (PENDING -> PROCESSING vs iterate()).
            addCustomScenario {
                initial { actor(IteratingCallbackTest::offer) }
                parallel {
                    thread { actor(IteratingCallbackTest::complete) }
                    thread { actor(IteratingCallbackTest::offer) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
            // 3. abort() races the success of the pending sub-task (the _aborting hand-over).
            addCustomScenario {
                initial { actor(IteratingCallbackTest::offer) }
                parallel {
                    thread { actor(IteratingCallbackTest::complete) }
                    thread { actor(IteratingCallbackTest::abort) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
            // 4. abort() while process() runs.
            addCustomScenario {
                parallel {
                    thread { actor(IteratingCallbackTest::offer) }
                    thread { actor(IteratingCallbackTest::abort) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
            // 5. abort() races the failure of the pending sub-task.
            addCustomScenario {
                initial { actor(IteratingCallbackTest::offer) }
                parallel {
                    thread { actor(IteratingCallbackTest::fail) }
                    thread { actor(IteratingCallbackTest::abort) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
            // 6. The sub-task completes before process() has returned SCHEDULED (PROCESSING_CALLED).
            addCustomScenario {
                parallel {
                    thread { actor(IteratingCallbackTest::offer) }
                    thread { actor(IteratingCallbackTest::complete); actor(IteratingCallbackTest::abort) }
                }
                post { actor(IteratingCallbackTest::finish) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises IteratingCallback, its State enum, AutoLock and the SLF4J logger once.
        init {
            val warm = IteratingCallbackTest()
            warm.offer(); check(warm.complete()); warm.offer(); check(warm.abort()); check(warm.complete())
            check(warm.finish().isEmpty())
            val warm2 = IteratingCallbackTest()
            warm2.offer(); check(warm2.fail()); check(warm2.finish().isEmpty())
        }
    }
}
