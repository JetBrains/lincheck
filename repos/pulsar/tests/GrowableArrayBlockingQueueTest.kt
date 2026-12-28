// Apache Pulsar 5.0.1 — GrowableArrayBlockingQueue: a two-lock array queue. Consumers hold `headLock`
// (ReentrantLock), producers hold `tailLock` (StampedLock, write mode); the array reference `data`, its
// slots and the two indices are plain, only `size` is volatile. A producer that finds the array full also
// takes `headLock` and moves the elements to a bigger array.
// Capacity 1, so that the second element forces the expansion and every slot is reused at once.
// Only the non-blocking operations are tested (take/poll with timeout wait on a Condition).
import org.apache.pulsar.common.util.collections.GrowableArrayBlockingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class GrowableArrayBlockingQueueTest {
    private val q = GrowableArrayBlockingQueue<Int>(1)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()
    @Operation fun size(): Int = q.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_500
        }
    }
        // 1. A full queue: a consumer polls while a producer offers (expansion, or reuse of the freed slot).
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(GrowableArrayBlockingQueueTest::offer, 1) }
                    parallel {
                        thread { actor(GrowableArrayBlockingQueueTest::poll) }
                        thread { actor(GrowableArrayBlockingQueueTest::offer, 2) }
                    }
                    post {
                        actor(GrowableArrayBlockingQueueTest::poll)
                        actor(GrowableArrayBlockingQueueTest::poll)
                    }
                }
            }
        }
        // 2. The same with two operations per thread.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(GrowableArrayBlockingQueueTest::offer, 1) }
                    parallel {
                        thread {
                            actor(GrowableArrayBlockingQueueTest::poll)
                            actor(GrowableArrayBlockingQueueTest::poll)
                        }
                        thread {
                            actor(GrowableArrayBlockingQueueTest::offer, 2)
                            actor(GrowableArrayBlockingQueueTest::offer, 3)
                        }
                    }
                    post {
                        actor(GrowableArrayBlockingQueueTest::poll)
                        actor(GrowableArrayBlockingQueueTest::poll)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
