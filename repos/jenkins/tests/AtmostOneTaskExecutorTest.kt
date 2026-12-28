// Jenkins core 2.594 — jenkins.util.AtmostOneTaskExecutor: "Executor-like class that executes a single task
// repeatedly, in such a way that a single execution can cover multiple pending queued requests", and "if someone
// brings more dirty cloths while a washer and dryer are in operation, the person has to mentally "schedule" the task
// and run the machines another time later, as the current batch is already in progress" (AtmostOneTaskExecutor.java:
// 18-26). submit() returns the future of the pending batch; the base executor runs one batch at a time and
// schedules the next one in a finally block (AtmostOneTaskExecutor.java:83-121), all under the monitor of `this`.
// The base executor here is manual: tasks wait in a queue until a test thread runs one with runOne().
// Contract checked by check(), which drains the queue: every future returned by submit() completes, and with the
// result of a task run that started after that submit() (a run that started earlier may have missed the change
// the submitter wants processed).
import jenkins.util.AtmostOneTaskExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** An executor whose tasks run only when a test thread calls [runOne]. */
class ManualExecutor : AbstractExecutorService() {
    private val queue = ConcurrentLinkedQueue<Runnable>()
    override fun execute(command: Runnable) { queue.add(command) }
    fun runOne(): Boolean {
        val r = queue.poll() ?: return false
        r.run()
        return true
    }
    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = ArrayList()
    override fun isShutdown(): Boolean = false
    override fun isTerminated(): Boolean = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
}

class AtmostOneTaskExecutorTest {
    private val base = ManualExecutor()
    private val started = AtomicInteger() // the number of task runs started so far; a run returns its number
    private val executor = AtmostOneTaskExecutor<Int>(base, Callable { started.incrementAndGet() })
    private val futures = ArrayList<Future<Int>>(4)  // distinct futures in the order first returned; under `this`
    private val submitted = ArrayList<IntArray>(4)   // per submit(): [future index, runs started before it]

    /** Returns the index of the returned future among the distinct futures seen so far. */
    @Operation fun submit(): Int {
        val before = started.get()
        val f = executor.submit()
        synchronized(this) {
            var i = 0
            while (i < futures.size && futures[i] !== f) i++
            if (i == futures.size) futures.add(f)
            submitted.add(intArrayOf(i, before))
            return i
        }
    }

    // Returns nothing: whether a batch is queued at this moment depends on whether the previous batch has
    // finished (the next one is queued in its finally block), which a sequential run cannot reproduce.
    @Operation fun runOne() { base.runOne() }

    /** Only after the parallel part: runs every queued task, then checks every submit()'s future. */
    @Operation fun check(): String {
        while (base.runOne()) { /* run every queued batch */ }
        synchronized(this) {
            val sb = StringBuilder()
            for (s in submitted) {
                val f = futures[s[0]]
                if (!f.isDone) sb.append("lost#").append(s[0]).append(' ')
                else if (f.get() <= s[1]) sb.append("stale#").append(s[0]).append(' ')
            }
            return if (sb.isEmpty()) "ok" else sb.toString()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                parallel {
                    thread { actor(AtmostOneTaskExecutorTest::submit); actor(AtmostOneTaskExecutorTest::runOne) }
                    thread { actor(AtmostOneTaskExecutorTest::submit); actor(AtmostOneTaskExecutorTest::runOne) }
                }
                post { actor(AtmostOneTaskExecutorTest::check) }
            }
            // A batch is running while two more submissions arrive.
            addCustomScenario {
                initial { actor(AtmostOneTaskExecutorTest::submit) }
                parallel {
                    thread { actor(AtmostOneTaskExecutorTest::runOne); actor(AtmostOneTaskExecutorTest::runOne) }
                    thread { actor(AtmostOneTaskExecutorTest::submit); actor(AtmostOneTaskExecutorTest::submit) }
                }
                post { actor(AtmostOneTaskExecutorTest::check) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(AtmostOneTaskExecutorTest::submit); actor(AtmostOneTaskExecutorTest::submit) }
                    thread { actor(AtmostOneTaskExecutorTest::runOne); actor(AtmostOneTaskExecutorTest::runOne) }
                }
                post { actor(AtmostOneTaskExecutorTest::check) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads AtmostOneTaskExecutor (static Logger) and CompletableFuture once, outside the model checker.
        init {
            val t = AtmostOneTaskExecutorTest()
            check(t.submit() == 0 && t.submit() == 0)
            t.runOne(); t.runOne()
            check(t.submit() == 1 && t.check() == "ok")
        }
    }
}
