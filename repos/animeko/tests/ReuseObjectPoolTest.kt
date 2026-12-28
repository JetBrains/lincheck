// animeko @ 6e12644 — ReuseObjectPool (me.him188.ani.app.domain.foundation.ReuseObjectPool,
// app/shared/app-data/src/commonMain/kotlin/domain/foundation/ReuseObjectPool.kt), the reference-counted pool of
// HttpClients behind HttpClientProvider (HttpClientProvider.kt:153).
// "An object pool that allows concurrent reuse of the same objects. [...] If the ref counter decreases to 0, the object
// is removed from the pool. More specifically, [onRelease] will be called on the [V] from the thread who decreases the
// ref counter to 0." (ReuseObjectPool.kt:19-24). Lock-free borrow/release on an atomic counter (lines 49-86, 93-130),
// creation and removal under a ReentrantLock, the map is a volatile copy-on-write field (lines 43-44).
//
// Two clients, A and B (each a non-parallel group, so each holds its own borrowed objects), borrow and release objects
// of one key. borrow() returns the object's id, negated when the object handed out was already released (closed).
// The validation checks that onRelease ran at most once per object and that exactly the objects nobody holds were
// released. The class is internal: the test is compiled with -Xfriend-paths=lib/local-src.jar.
import me.him188.ani.app.domain.foundation.ReuseObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PooledObject(val id: Int) {
    @Volatile var released = false
}

class ReuseObjectPoolTest {
    private val created = ArrayList<PooledObject>() // appended by newInstance, which the pool calls under its lock
    @Volatile private var doubleRelease = false
    private val pool = ReuseObjectPool<String, PooledObject>(
        newInstance = { PooledObject(created.size + 1).also { created.add(it) } },
        onRelease = { o ->
            if (o.released) doubleRelease = true
            o.released = true
        },
    )
    private val heldA = ArrayList<PooledObject>()
    private val heldB = ArrayList<PooledObject>()

    private fun borrow(held: MutableList<PooledObject>): Int {
        val o = pool.borrow(KEY)
        held.add(o)
        return if (o.released) -o.id else o.id
    }

    private fun release(held: MutableList<PooledObject>): Int {
        if (held.isEmpty()) return 0
        val o = held.removeAt(held.size - 1)
        pool.release(KEY, o)
        return o.id
    }

    @Operation(nonParallelGroup = "A") fun borrowA(): Int = borrow(heldA)
    @Operation(nonParallelGroup = "A") fun releaseA(): Int = release(heldA)
    @Operation(nonParallelGroup = "B") fun borrowB(): Int = borrow(heldB)
    @Operation(nonParallelGroup = "B") fun releaseB(): Int = release(heldB)

    @Validate fun validate() {
        check(!doubleRelease) { "onRelease ran twice for one object" }
        for (o in created) {
            val held = o in heldA || o in heldB
            check(o.released == !held) { "object ${o.id}: released=${o.released} held=$held" }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 5
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // The last reference goes away while the other client borrows: removal races with re-creation.
            addCustomScenario {
                initial { actor(ReuseObjectPoolTest::borrowA) }
                parallel {
                    thread { actor(ReuseObjectPoolTest::releaseA); actor(ReuseObjectPoolTest::borrowA) }
                    thread { actor(ReuseObjectPoolTest::borrowB); actor(ReuseObjectPoolTest::releaseB) }
                }
                post { actor(ReuseObjectPoolTest::borrowA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val KEY = "client"

        init {
            ReuseObjectPoolTest().run {
                check(borrowA() == 1); check(borrowB() == 1); check(releaseA() == 1); check(releaseB() == 1)
                check(borrowB() == 2); validate()
            }
        }
    }
}
