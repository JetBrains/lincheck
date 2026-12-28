// QuestDB io.questdb.mp.ConcurrentQueue (port of .NET's ConcurrentQueue): "A thread-safe first in-first out
// (FIFO) unlimited concurrent queue", built from linked bounded segments.
// The segments are linked through the plain field ConcurrentQueueSegment.nextSegment, written under
// crossSegmentLock and read without it by dequeuers. A first segment of 2 slots makes the third element
// take the cross-segment path. Compiled from the unmodified 10.2.0 sources (java-src/), see RESULT.md.
import io.questdb.mp.ConcurrentQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentQueueTest {
    private val q: ConcurrentQueue<Int?> = ConcurrentQueue.createConcurrentObjectQueue<Int?>(2)

    @Operation fun enqueue(x: Int) = q.enqueue(x)
    @Operation fun dequeue(): Int? = q.tryDequeueValue(null)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
        }
    }
        // The enqueuer freezes the full first segment and links a new one while the dequeuer drains across it.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentQueueTest::enqueue, 1); actor(ConcurrentQueueTest::enqueue, 2) }
                    parallel {
                        thread { actor(ConcurrentQueueTest::enqueue, 3); actor(ConcurrentQueueTest::enqueue, 4) }
                        thread { actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue) }
                    }
                    post { actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue) }
                }
            }
        }
        // Two enqueuers race for the slow path (freeze + new segment), each then dequeues.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentQueueTest::enqueue, 1); actor(ConcurrentQueueTest::enqueue, 2) }
                    parallel {
                        thread { actor(ConcurrentQueueTest::enqueue, 3); actor(ConcurrentQueueTest::dequeue) }
                        thread { actor(ConcurrentQueueTest::enqueue, 4); actor(ConcurrentQueueTest::dequeue) }
                    }
                    post { actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue) }
                }
            }
        }
        // Two dequeuers race to move `head` from the frozen, emptied first segment to the second one.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentQueueTest::enqueue, 1); actor(ConcurrentQueueTest::enqueue, 2); actor(ConcurrentQueueTest::enqueue, 3)
                    }
                    parallel {
                        thread { actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue) }
                        thread { actor(ConcurrentQueueTest::dequeue); actor(ConcurrentQueueTest::dequeue) }
                    }
                    post { actor(ConcurrentQueueTest::dequeue) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
