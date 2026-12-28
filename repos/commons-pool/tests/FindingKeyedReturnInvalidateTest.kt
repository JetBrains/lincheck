// commons-pool2 2.13.1 — GenericKeyedObjectPool: returnObject and invalidateObject of the same borrowed object,
// called at the same time, both destroy it. The per-key instance count is decremented twice, so the pool later
// creates more objects than maxTotalPerKey allows.
// The same race in GenericObjectPool was reported as POOL-419 and fixed in 2.13.0 by running returnObject under the
// pooled object's monitor; GenericKeyedObjectPool.returnObject did not get that change
// (ControlPoolReturnInvalidateTest runs the same scenario on GenericObjectPool).
import org.apache.commons.pool2.BaseKeyedPooledObjectFactory
import org.apache.commons.pool2.BasePooledObjectFactory
import org.apache.commons.pool2.PooledObject
import org.apache.commons.pool2.impl.DefaultPooledObject
import org.apache.commons.pool2.impl.GenericKeyedObjectPool
import org.apache.commons.pool2.impl.GenericObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FindingKeyedReturnInvalidateTest {
    companion object {
        init { warmUpPools() }
    }

    private val counter = LiveCounter(1)
    private val key = Key(2)
    // maxIdlePerKey = 0: every returned object is destroyed instead of kept idle.
    private val pool = GenericKeyedObjectPool(
        KeyedResFactory(counter), keyedPoolConfig(maxTotal = -1, maxTotalPerKey = 1, maxIdlePerKey = 0)
    )
    @Volatile private var held: Res? = null

    @Operation
    fun borrow(): String = try {
        val r = pool.borrowObject(key)
        held = r
        counter.check(r)
    } catch (e: Exception) {
        errorName(e)
    }

    // Which of ret/invalidate reports the conflict (IllegalStateException) is not checked: invalidateObject
    // deliberately skips an object that is already INVALID. The final borrows check what the pool kept.
    @Operation
    fun ret() {
        try { pool.returnObject(key, held!!) } catch (e: IllegalStateException) {}
    }

    @Operation
    fun invalidate() {
        try { pool.invalidateObject(key, held!!) } catch (e: IllegalStateException) {}
    }

    // Borrow the only object of the key; return it and invalidate it at the same time; then borrow twice.
    // Sequentially one of ret/invalidate throws IllegalStateException and the second final borrow finds the key
    // exhausted (maxTotalPerKey = 1).
    private fun options() = LincheckSettings {
        modelChecking {
            // Loops of more than 10 iterations outside the parallel part end the classic exploration after one
            // invocation (defect L24b); loops of more than 50 are reported as hangs (L32).
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingKeyedReturnInvalidateTest::borrow) }
                parallel {
                    thread { actor(FindingKeyedReturnInvalidateTest::ret) }
                    thread { actor(FindingKeyedReturnInvalidateTest::invalidate) }
                }
                post {
                    actor(FindingKeyedReturnInvalidateTest::borrow)
                    actor(FindingKeyedReturnInvalidateTest::borrow)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * The same interleaving forced with two real threads, without the checker: the pooled object's `deallocate()`
     * (called by `returnObject`) starts a second thread that invalidates the object and waits for it, so the
     * invalidation runs exactly between `deallocate()` and the destroy of `returnObject`.
     * The keyed pool destroys the object twice and then creates a second object for a key capped at one;
     * `GenericObjectPool` (POOL-419 fix) blocks the invalidating thread on the object's monitor until the return is done,
     * so the hook cannot wait for it there: it is started in the hook and joined after `returnObject`.
     */
    @Test fun forcedInterleaving() {
        // Keyed pool.
        run {
            val counter = LiveCounter(1)
            val destroyCalls = AtomicInteger()
            var hook: (() -> Unit)? = null
            val factory = object : BaseKeyedPooledObjectFactory<Key, Res>() {
                override fun create(key: Key): Res = counter.made()
                override fun wrap(value: Res): PooledObject<Res> = object : DefaultPooledObject<Res>(value) {
                    override fun deallocate(): Boolean = super.deallocate().also { hook?.invoke() }
                }
                override fun destroyObject(key: Key, p: PooledObject<Res>) {
                    destroyCalls.incrementAndGet()
                    counter.destroyed(p.getObject())
                }
            }
            val k = Key(2)
            val pool = GenericKeyedObjectPool(factory, keyedPoolConfig(maxTotal = -1, maxTotalPerKey = 1, maxIdlePerKey = 0))
            val a = pool.borrowObject(k)
            hook = { hook = null; thread { pool.invalidateObject(k, a) }.join() }
            pool.returnObject(k, a)
            val second = pool.borrowObject(k)
            val third = runCatching { pool.borrowObject(k) }
            println("FORCED keyed: destroyObject calls for one object=${destroyCalls.get()}, " +
                "destroyedCount=${pool.destroyedCount}, createdCount=${pool.createdCount}, " +
                "third borrow=${third.map { "returned an object" }.getOrElse { it.javaClass.simpleName }}, " +
                "live objects above maxTotalPerKey=1: ${counter.overflow.get()}, second=${second !== a}, " +
                "numActive=${pool.numActive}, numActive(key)=${pool.getNumActive(k)}")
            // The second object was registered in a per-key deque that the pool has since dropped.
            val returnSecond = runCatching { pool.returnObject(k, second) }
            println("FORCED keyed: returnObject(second) -> " +
                returnSecond.map { "ok" }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" })
            check(destroyCalls.get() == 2 && third.isSuccess && counter.overflow.get()) { "keyed pool: no double destroy" }
        }
        // GenericObjectPool control.
        run {
            val counter = LiveCounter(1)
            val destroyCalls = AtomicInteger()
            var hook: (() -> Unit)? = null
            var invalidator: Thread? = null
            val factory = object : BasePooledObjectFactory<Res>() {
                override fun create(): Res = counter.made()
                override fun wrap(obj: Res): PooledObject<Res> = object : DefaultPooledObject<Res>(obj) {
                    override fun deallocate(): Boolean = super.deallocate().also { hook?.invoke() }
                }
                override fun destroyObject(p: PooledObject<Res>) {
                    destroyCalls.incrementAndGet()
                    counter.destroyed(p.getObject())
                }
            }
            val pool = GenericObjectPool(factory, poolConfig(maxTotal = 1, maxIdle = 0))
            val a = pool.borrowObject()
            hook = { hook = null; invalidator = thread { runCatching { pool.invalidateObject(a) } } }
            pool.returnObject(a)
            invalidator!!.join()
            pool.borrowObject()
            val third = runCatching { pool.borrowObject() }
            println("FORCED control GenericObjectPool: destroyObject calls=${destroyCalls.get()}, " +
                "destroyedCount=${pool.destroyedCount}, third borrow=" +
                "${third.map { "returned an object" }.getOrElse { it.javaClass.simpleName }}, overflow=${counter.overflow.get()}")
            check(destroyCalls.get() == 1 && third.isFailure && !counter.overflow.get()) { "control: unexpected" }
        }
    }
}
