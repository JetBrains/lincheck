// airlift concurrent 305 — AsyncSemaphore (@ThreadSafe): "Guarantees that no more than maxPermits of tasks will be
// run concurrently" (AsyncSemaphore.java:37-42). One permit, a direct submit executor, and a submitter whose futures
// the test completes: a permit counter (AtomicInteger) and a ConcurrentLinkedQueue of tasks hand the permit over.
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.airlift.concurrent.AsyncSemaphore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Function

/** The semaphore's submitter: starts the task by handing it to the test. */
class StartTask(private val test: AsyncSemaphoreTest) : Function<Int, ListenableFuture<Int>> {
    override fun apply(task: Int): ListenableFuture<Int> = test.start()
}

class AsyncSemaphoreTest {
    // Created by the create() operation inside the explored execution: the semaphore's constructor builds the
    // capturing method reference this::runNext, which the checker cannot follow when it is created before.
    private var semaphore: AsyncSemaphore<Int, Int>? = null
    private val running = AtomicInteger()
    private val started = AtomicInteger()
    private val overlap = AtomicBoolean()
    private val current = AtomicReference<SettableFuture<Int>?>()

    fun start(): ListenableFuture<Int> {
        if (running.incrementAndGet() > 1) overlap.set(true)
        started.incrementAndGet()
        val f = SettableFuture.create<Int>()
        current.set(f)
        return f
    }

    @Operation fun create() {
        semaphore = AsyncSemaphore(1, DirectExecutor(), StartTask(this))
    }

    @Operation fun submit(task: Int) {
        semaphore!!.submit(task)
    }

    /**
     * Completes the running task, if its future has been created yet; the semaphore then starts the next queued
     * task in this thread. Returns nothing: a task the semaphore has dequeued may not have reached the submitter yet,
     * and nothing is promised about that moment (a first version that returned "found a task" failed on exactly that).
     */
    @Operation fun complete() {
        val f = current.getAndSet(null) ?: return
        running.decrementAndGet()
        f.set(0)
    }

    /** After the parallel part: completes the running tasks one by one (each completion starts the next one). */
    @Operation fun drain() {
        for (i in 0 until 4) complete()
    }

    @Operation fun state(): String = StringBuilder()
        .append("started=").append(started.get())
        .append(" running=").append(running.get())
        .append(" overlap=").append(overlap.get())
        .toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            // A submit races with the completion of the running task: the permit must go to the queued task.
            addCustomScenario {
                initial { actor(AsyncSemaphoreTest::create) }
                parallel {
                    thread {
                        actor(AsyncSemaphoreTest::submit, 1)
                        actor(AsyncSemaphoreTest::complete)
                    }
                    thread { actor(AsyncSemaphoreTest::submit, 2) }
                }
                post {
                    actor(AsyncSemaphoreTest::drain)
                    actor(AsyncSemaphoreTest::state)
                }
            }
            // One task running and one queued; a completion races with a third submit.
            addCustomScenario {
                initial {
                    actor(AsyncSemaphoreTest::create)
                    actor(AsyncSemaphoreTest::submit, 1)
                    actor(AsyncSemaphoreTest::submit, 2)
                }
                parallel {
                    thread { actor(AsyncSemaphoreTest::complete) }
                    thread { actor(AsyncSemaphoreTest::submit, 3) }
                }
                post {
                    actor(AsyncSemaphoreTest::drain)
                    actor(AsyncSemaphoreTest::state)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises AsyncSemaphore and Guava's futures once, outside the model checker.
        init {
            val t = AsyncSemaphoreTest()
            t.create(); t.submit(1); t.submit(2)
            t.drain()
            check(t.state() == "started=2 running=0 overlap=false")
        }
    }
}
