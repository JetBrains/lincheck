// ktor-io 3.6.1 — io.ktor.utils.io.pool.DefaultPool: a lock-free stack of slot indices.
// `top` (version in the high half, slot index in the low half) is atomic, the pooled instances sit in an
// AtomicReferenceArray, and the links between slots are a PLAIN IntArray (`next`, DefaultPool.kt:50), written at
// DefaultPool.kt:91 before the CAS of `top` and read at DefaultPool.kt:105 between the volatile read and the CAS.
//
// Contract (ObjectPool, Pool.kt:18-29): "borrow an instance. Pool can recycle an old instance or create a new one" and
// "Recycle an instance. Should be recycled what was borrowed before otherwise could fail".
// The test therefore recycles only instances it has borrowed, each of them at most once (see `recycle`), and
// never uses an instance after recycling it. An instance is identified by its id; -1 is an instance created on demand.
import io.ktor.utils.io.pool.DefaultPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicIntegerArray

const val PRE_BORROWED = 3

class PooledItem(@JvmField val id: Int)

/** Capacity 2 gives 8 slots, so a `recycle` of one of the three test instances always finds a free slot. */
class ItemPool : DefaultPool<PooledItem>(2) {
    private var produced = 0

    // Numbers the instances borrowed by the test constructor; after that the field is only read.
    override fun produceInstance(): PooledItem {
        val n = produced
        if (n >= PRE_BORROWED) return PooledItem(-1)
        produced = n + 1
        return PooledItem(n)
    }
}

@Param(name = "item", gen = IntGen::class, conf = "0:2")
class DefaultPoolTest {
    private val pool = ItemPool()

    // Borrowed from the (empty) pool before the scenario starts: ids 0, 1, 2.
    private val held = arrayOf(pool.borrow(), pool.borrow(), pool.borrow())

    // Test-side guard: an instance goes back to the pool at most once.
    private val recycled = AtomicIntegerArray(PRE_BORROWED)

    @Operation
    fun recycle(@Param(name = "item") i: Int): Boolean {
        if (!recycled.compareAndSet(i, 0, 1)) return false
        pool.recycle(held[i])
        return true
    }

    /** The borrower keeps the instance for good. */
    @Operation
    fun borrow(): Int = pool.borrow().id

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 2
        }
    }
        // ABA on the slot index: while one thread is between reading `top`/`next` and its CAS, the other pops both
        // instances and pushes a third one into the slot the first thread has read as the top.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(DefaultPoolTest::recycle, 0); actor(DefaultPoolTest::recycle, 1) }
                    parallel {
                        thread { actor(DefaultPoolTest::borrow) }
                        thread { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::recycle, 2) }
                    }
                    post { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow) }
                }
            }
        }
        // A popper follows the plain `next` links written by a concurrent pusher.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(DefaultPoolTest::recycle, 0); actor(DefaultPoolTest::recycle, 1) }
                        thread { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow) }
                    }
                    post { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow) }
                }
            }
        }
        // Two pushers and a popper.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(DefaultPoolTest::recycle, 0) }
                        thread { actor(DefaultPoolTest::recycle, 1) }
                        thread { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow) }
                    }
                    post { actor(DefaultPoolTest::borrow); actor(DefaultPoolTest::borrow) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
