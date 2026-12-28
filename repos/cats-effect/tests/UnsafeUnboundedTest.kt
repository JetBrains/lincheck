// cats-effect 3.7.1 — cats.effect.std.UnsafeUnbounded, the lock-free MPMC linked queue behind
// Queue.unbounded / Queue.unsafeUnbounded (the buffer) and behind every async Queue (the lists of waiting
// takers and offerers). `first`, `last` and the cells' next pointers are AtomicReferences (volatile);
// the payload of a cell is a plain field that is written before the cell is published, read by the taker
// that won the CAS on `first`, and nulled afterwards ("You want a lazySet here").
// take() throws the FailureSignal singleton when the queue is empty.
//
// Only put/take are tested: size() is a traversal without a snapshot guarantee, and clearing a cell through
// the handle returned by put() is a deliberate race with take() (the callers compensate, Queue.scala:652-657).
package cats.effect.std

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class UnsafeUnboundedTest {
    private val queue = UnsafeUnbounded<Int>()

    @Operation
    fun put(x: Int) {
        queue.put(x)
    }

    /** The element, or -1 when the queue is empty (FailureSignal). */
    @Operation
    fun take(): Int? =
        try {
            queue.take()
        } catch (e: RuntimeException) {
            if (e is scala.util.control.NoStackTrace) -1 else throw e
        }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
        }
    }
        // a take empties the queue while a put appends: the taker has to repair `first` for the putter
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(UnsafeUnboundedTest::put, 1) }
                    parallel {
                        thread { actor(UnsafeUnboundedTest::take); actor(UnsafeUnboundedTest::take) }
                        thread { actor(UnsafeUnboundedTest::put, 2); actor(UnsafeUnboundedTest::take) }
                    }
                    post { actor(UnsafeUnboundedTest::take) }
                }
            }
        }
        // two producers and two consumers on an empty queue
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(UnsafeUnboundedTest::put, 1); actor(UnsafeUnboundedTest::take) }
                        thread { actor(UnsafeUnboundedTest::put, 2); actor(UnsafeUnboundedTest::take) }
                    }
                    post { actor(UnsafeUnboundedTest::take); actor(UnsafeUnboundedTest::take) }
                }
            }
        }
        // two consumers race for the elements while one of them also produces
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(UnsafeUnboundedTest::put, 1); actor(UnsafeUnboundedTest::put, 2) }
                    parallel {
                        thread { actor(UnsafeUnboundedTest::take); actor(UnsafeUnboundedTest::put, 3) }
                        thread { actor(UnsafeUnboundedTest::take); actor(UnsafeUnboundedTest::take) }
                    }
                    post { actor(UnsafeUnboundedTest::take) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
