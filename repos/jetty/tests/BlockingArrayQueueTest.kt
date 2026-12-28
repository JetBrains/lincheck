// Jetty 12.1.16 — BlockingArrayQueue, the two-lock growable array queue behind QueuedThreadPool.
// offer() writes the element slot (plain) under the tail lock, poll()/peek() read and clear it (plain) under the
// head lock; the only link between the two sides is the AtomicInteger `_size`. The queue starts with capacity 1
// and may grow to 3 (ArrayUtil.growCapacity(1, 1, 3) = 3), so the scenarios cover the grow under both locks,
// the full queue and the wrap-around of the circular array. Only the non-blocking operations are tested.
import org.eclipse.jetty.util.BlockingArrayQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class BlockingArrayQueueTest {
    private val q = BlockingArrayQueue.newInstance<Int>(1, 3)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()
    @Operation fun size(): Int = q.size
    @Operation fun remove(x: Int): Boolean = q.remove(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // 1. The queue grows from 1 to 3 slots (both locks) while a consumer polls (head lock).
            addCustomScenario {
                initial { actor(BlockingArrayQueueTest::offer, 1) }
                parallel {
                    thread { actor(BlockingArrayQueueTest::poll) }
                    thread { actor(BlockingArrayQueueTest::offer, 2); actor(BlockingArrayQueueTest::offer, 3) }
                }
                post { actor(BlockingArrayQueueTest::peek); actor(BlockingArrayQueueTest::size) }
            }
            // 2. A full queue at max capacity: a poll frees the slot that the next offer reuses (wrap-around).
            addCustomScenario {
                initial {
                    actor(BlockingArrayQueueTest::offer, 1)
                    actor(BlockingArrayQueueTest::offer, 2)
                    actor(BlockingArrayQueueTest::offer, 3)
                }
                parallel {
                    thread { actor(BlockingArrayQueueTest::poll); actor(BlockingArrayQueueTest::peek) }
                    thread { actor(BlockingArrayQueueTest::offer, 4) }
                }
                post { actor(BlockingArrayQueueTest::poll); actor(BlockingArrayQueueTest::size) }
            }
            // 3. remove(Object) (both locks, shifts the array) against a poll and an offer.
            addCustomScenario {
                initial { actor(BlockingArrayQueueTest::offer, 1); actor(BlockingArrayQueueTest::offer, 2) }
                parallel {
                    thread { actor(BlockingArrayQueueTest::remove, 2) }
                    thread { actor(BlockingArrayQueueTest::poll); actor(BlockingArrayQueueTest::offer, 3) }
                }
                post { actor(BlockingArrayQueueTest::poll); actor(BlockingArrayQueueTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the queue, AutoLock and MemoryUtils once, outside the model checker.
        init {
            val warm = BlockingArrayQueue.newInstance<Int>(1, 3)
            check(warm.offer(1) && warm.offer(2) && warm.peek() == 1 && warm.remove(2) && warm.poll() == 1)
        }
    }
}
