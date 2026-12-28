// jackson-core 2.23.0 — RecyclerPool.LockFreePoolBase (the pool behind JsonRecyclerPools.LockFreePool): a Treiber
// stack whose nodes have a plain `next` field (RecyclerPool.java:386-393), pushed and popped with CAS on an
// AtomicReference head (lines 340-368); the popper clears `next` with a plain store after its CAS (line 352).
// The pooled values are real BufferRecyclers, so acquireAndLinkPooled/releaseToPool also hand the recycler's plain
// `_pool` link (BufferRecycler.java:107, 250-275) from thread to thread; withPool() throws IllegalStateException
// ("already linked") when it meets a recycler that is still linked, i.e. one handed out twice.
@file:Suppress("DEPRECATION")

import com.fasterxml.jackson.core.util.BufferRecycler
import com.fasterxml.jackson.core.util.RecyclerPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A BufferRecycler with an identity the results can show; 0 marks one the pool had to create. */
class TaggedRecycler(val id: Int) : BufferRecycler(1, 1)

/** The same subclass shape as JsonRecyclerPools.LockFreePool, without its static GLOBAL instance. */
class TaggedLockFreePool : RecyclerPool.LockFreePoolBase<BufferRecycler>(RecyclerPool.StatefulImplBase.SERIALIZATION_NON_SHARED) {
    override fun createPooled(): BufferRecycler = TaggedRecycler(0)
}

// Each operation makes at most one successful CAS on `head`, so with two operations per thread no CAS loop
// can fail three times in a row (the retry limit of lines 346 and 362 is never reached) and the pool is a
// LIFO stack: the test class run sequentially is the specification.
@Param(name = "id", gen = IntGen::class, conf = "2:4")
class LockFreePoolTest {
    private val pool = TaggedLockFreePool()

    /** A user returns a recycler it obtained and linked (here: a new one) to the pool. */
    @Operation fun release(@Param(name = "id") id: Int) {
        TaggedRecycler(id).withPool(pool).releaseToPool()
    }

    /** A user obtains a recycler and keeps it (it stays linked, so a second hand-out of it would throw). */
    @Operation fun acquire(): Int = (pool.acquireAndLinkPooled() as TaggedRecycler).id

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The pusher's first CAS fails because the popper took the old head; it re-reads head (now null),
            // rewrites its node's plain `next` and pushes again. The popper's next pop must read the rewritten
            // `next` (null), not the stale one (the node it already popped), or that recycler is handed out twice.
            addCustomScenario {
                initial { actor(LockFreePoolTest::release, 2) }
                parallel {
                    thread { actor(LockFreePoolTest::release, 3) }
                    thread { actor(LockFreePoolTest::acquire); actor(LockFreePoolTest::acquire) }
                }
                post { actor(LockFreePoolTest::acquire) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the pool and recycler classes once, outside the model checker.
        init {
            val warm = TaggedLockFreePool()
            TaggedRecycler(2).withPool(warm).releaseToPool()
            check((warm.acquireAndLinkPooled() as TaggedRecycler).id == 2)
            check((warm.acquireAndLinkPooled() as TaggedRecycler).id == 0)
        }
    }
}
