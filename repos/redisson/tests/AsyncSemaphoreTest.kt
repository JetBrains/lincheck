// Redisson 4.8.0 — org.redisson.misc.AsyncSemaphore (AtomicInteger permit counter + FastRemovalQueue of waiters).
// acquire() returns a CompletableFuture that is completed when a permit is handed over; release() returns a permit.
// Checked property: at rest no permit is lost and no waiter is stranded, i.e. the numbers of granted and
// cancelled acquires, free permits and queued waiters are the ones every sequential order gives.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.redisson.misc.AsyncSemaphore
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

class AsyncSemaphoreTest {
    private val sem = AsyncSemaphore(1)

    // The futures returned by acquire(), in the order of the calls.
    private val futures = AtomicReferenceArray<CompletableFuture<Void>>(8)
    private val created = AtomicInteger()

    // Whether the future is already completed when acquire() returns is not reported:
    // a concurrent release() may complete it between the queueing and the return.
    @Operation fun acquire() { futures.set(created.getAndIncrement(), sem.acquire()) }

    @Operation fun release() { sem.release() }

    /** Cancels the future of the i-th acquire() of the scenario's initial part. */
    @Operation fun cancel(i: Int): Boolean = futures.get(i).cancel(false)

    @Operation fun granted(): Int {
        var n = 0
        for (i in 0 until created.get()) {
            val f = futures.get(i)
            if (f.isDone && !f.isCancelled) n++
        }
        return n
    }

    @Operation fun cancelled(): Int {
        var n = 0
        for (i in 0 until created.get()) {
            if (futures.get(i).isCancelled) n++
        }
        return n
    }

    @Operation fun permits(): Int = sem.getCounter()
    @Operation fun queued(): Int = sem.queueSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
        }
    }
        // The permit is taken; a waiter queues while the permit is released.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(AsyncSemaphoreTest::acquire) }
                    parallel {
                        thread { actor(AsyncSemaphoreTest::acquire) }
                        thread { actor(AsyncSemaphoreTest::release) }
                    }
                    post {
                        actor(AsyncSemaphoreTest::granted)
                        actor(AsyncSemaphoreTest::permits)
                        actor(AsyncSemaphoreTest::queued)
                    }
                }
            }
        }
        // The permit is taken and one waiter is queued; the waiter is cancelled while the permit is released.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(AsyncSemaphoreTest::acquire)
                        actor(AsyncSemaphoreTest::acquire)
                    }
                    parallel {
                        thread { actor(AsyncSemaphoreTest::cancel, 1) }
                        thread { actor(AsyncSemaphoreTest::release) }
                    }
                    post {
                        actor(AsyncSemaphoreTest::acquire)
                        actor(AsyncSemaphoreTest::granted)
                        actor(AsyncSemaphoreTest::cancelled)
                        actor(AsyncSemaphoreTest::permits)
                        actor(AsyncSemaphoreTest::queued)
                    }
                }
            }
        }
        // The permit is taken; two threads queue a waiter and then release a permit each.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(AsyncSemaphoreTest::acquire) }
                    parallel {
                        thread {
                            actor(AsyncSemaphoreTest::acquire)
                            actor(AsyncSemaphoreTest::release)
                        }
                        thread {
                            actor(AsyncSemaphoreTest::acquire)
                            actor(AsyncSemaphoreTest::release)
                        }
                    }
                    post {
                        actor(AsyncSemaphoreTest::granted)
                        actor(AsyncSemaphoreTest::permits)
                        actor(AsyncSemaphoreTest::queued)
                    }
                }
            }
        }
        // The permit is free; three acquires and one release.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread {
                            actor(AsyncSemaphoreTest::acquire)
                            actor(AsyncSemaphoreTest::acquire)
                        }
                        thread {
                            actor(AsyncSemaphoreTest::release)
                            actor(AsyncSemaphoreTest::acquire)
                        }
                    }
                    post {
                        actor(AsyncSemaphoreTest::granted)
                        actor(AsyncSemaphoreTest::permits)
                        actor(AsyncSemaphoreTest::queued)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
