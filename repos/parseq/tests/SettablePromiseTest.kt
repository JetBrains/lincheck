// ParSeq 4.0.1 — com.linkedin.parseq.promise.SettablePromiseImpl (created by Promises.settable()).
// done/fail race against get/isDone/isFailed and addListener. The promise is resolved under a monitor
// (`_lock`), its value and error are volatile, and "done" is a CountDownLatch: every listener must be
// notified exactly once and must see the resolved value, whichever side of the resolution it was added on.
import com.linkedin.parseq.promise.PromiseListener
import com.linkedin.parseq.promise.Promises
import com.linkedin.parseq.promise.SettablePromise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SettablePromiseTest {
    private val p: SettablePromise<Int> = Promises.settable()
    private val added = AtomicInteger()
    private val notified = AtomicInteger()
    private val seenSum = AtomicInteger()
    private val notDoneInListener = AtomicInteger()

    @Operation fun done(@Param(gen = IntGen::class, conf = "2:3") v: Int) = p.done(v)
    @Operation fun fail() = p.fail(IllegalStateException("failed"))
    @Operation fun get(): Int = p.get()
    @Operation fun isDone(): Boolean = p.isDone
    @Operation fun isFailed(): Boolean = p.isFailed

    /**
     * Adds a listener and returns whether it had been notified by the time addListener returned
     * ("If the promise has already been resolved then the listener is notified immediately", Promise.java).
     */
    @Operation fun addListener(): Boolean {
        val called = AtomicBoolean()
        added.incrementAndGet()
        p.addListener(PromiseListener { r ->
            if (!r.isDone) notDoneInListener.incrementAndGet()
            seenSum.addAndGet(if (r.isFailed) -1 else r.get())
            notified.incrementAndGet()
            called.set(true)
        })
        return called.get()
    }

    /** After all threads have finished: each listener was notified once, after resolution, with the final value. */
    @Validate fun listenersNotifiedOnce() {
        val done = p.isDone
        check(notified.get() == (if (done) added.get() else 0)) { "notified=${notified.get()} added=${added.get()} done=$done" }
        check(notDoneInListener.get() == 0) { "a listener saw an unresolved promise" }
        if (done) check(seenSum.get() == added.get() * (if (p.isFailed) -1 else p.get())) { "a listener saw a wrong value" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A listener registered before, one racing with done, and done racing with fail.
            addCustomScenario {
                initial { actor(SettablePromiseTest::addListener) }
                parallel {
                    thread { actor(SettablePromiseTest::done, 2); actor(SettablePromiseTest::addListener) }
                    thread { actor(SettablePromiseTest::addListener); actor(SettablePromiseTest::fail) }
                }
                post { actor(SettablePromiseTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Initialise the library classes (static logger, Continuations, exception classes) outside the checker.
            val w = Promises.settable<Int>()
            w.addListener { }
            w.done(2)
            w.addListener { }
            runCatching { w.done(3) }
            val f = Promises.settable<Int>()
            runCatching { f.get() }
            f.fail(IllegalStateException("warm-up"))
            runCatching { f.get() }
        }
    }
}
