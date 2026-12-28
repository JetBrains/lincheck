// Shared fixtures for the commons-pool2 2.13.1 tests: a trivial pooled resource and factories that
// detect two contract breaks without relying on object identity:
//  - a borrowed object that the factory has already destroyed ("DESTROYED");
//  - more live objects than the pool's cap ("OVERFLOW"), counted as makeObject minus first destroyObject.
import org.apache.commons.pool2.BaseKeyedPooledObjectFactory
import org.apache.commons.pool2.BasePooledObjectFactory
import org.apache.commons.pool2.PooledObject
import org.apache.commons.pool2.impl.DefaultEvictionPolicy
import org.apache.commons.pool2.impl.DefaultPooledObject
import org.apache.commons.pool2.impl.GenericKeyedObjectPool
import org.apache.commons.pool2.impl.GenericKeyedObjectPoolConfig
import org.apache.commons.pool2.impl.GenericObjectPool
import org.apache.commons.pool2.impl.GenericObjectPoolConfig
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Res {
    val destroyed = AtomicBoolean()
}

/** A pool key; its hash code is 2 (a hash code of 1 is mangled by the checker, GUIDE-RUN2 §6). */
data class Key(val id: Int)

/** Counts live objects; raises [overflow] when more than [maxLive] exist at once. */
class LiveCounter(private val maxLive: Int) {
    private val live = AtomicInteger()
    val overflow = AtomicBoolean()

    fun made(): Res {
        if (live.incrementAndGet() > maxLive) overflow.set(true)
        return Res()
    }

    fun destroyed(r: Res) {
        // Count a destroy only once per object, so that a double destroy shows up as an overflow later.
        if (r.destroyed.compareAndSet(false, true)) live.decrementAndGet()
    }

    /** What a borrow reports: "ok", or the broken invariant. */
    fun check(r: Res): String = when {
        overflow.get() -> "OVERFLOW"
        r.destroyed.get() -> "DESTROYED"
        else -> "ok"
    }
}

class ResFactory(val counter: LiveCounter) : BasePooledObjectFactory<Res>() {
    override fun create(): Res = counter.made()
    override fun wrap(obj: Res): PooledObject<Res> = DefaultPooledObject(obj)
    override fun destroyObject(p: PooledObject<Res>) = counter.destroyed(p.getObject())
}

class KeyedResFactory(val counter: LiveCounter) : BaseKeyedPooledObjectFactory<Key, Res>() {
    override fun create(key: Key): Res = counter.made()
    override fun wrap(value: Res): PooledObject<Res> = DefaultPooledObject(value)
    override fun destroyObject(key: Key, p: PooledObject<Res>) = counter.destroyed(p.getObject())
}

// Common configuration: non-blocking borrow, no JMX registration (a JVM-global registry), an explicit eviction
// policy (the default is loaded by reflection), no evictor thread, no timing statistics.
fun poolConfig(maxTotal: Int, maxIdle: Int): GenericObjectPoolConfig<Res> = GenericObjectPoolConfig<Res>().apply {
    setMaxTotal(maxTotal)
    setMaxIdle(maxIdle)
    setBlockWhenExhausted(false)
    setJmxEnabled(false)
    setEvictionPolicy(DefaultEvictionPolicy())
    setCollectDetailedStatistics(false)
}

fun keyedPoolConfig(maxTotal: Int, maxTotalPerKey: Int, maxIdlePerKey: Int): GenericKeyedObjectPoolConfig<Res> =
    GenericKeyedObjectPoolConfig<Res>().apply {
        setMaxTotal(maxTotal)
        setMaxTotalPerKey(maxTotalPerKey)
        setMaxIdlePerKey(maxIdlePerKey)
        setBlockWhenExhausted(false)
        setJmxEnabled(false)
        setEvictionPolicy(DefaultEvictionPolicy())
        setCollectDetailedStatistics(false)
    }

fun errorName(e: Exception): String = e.javaClass.simpleName

private var warmedUp = false

/**
 * Runs the pool operations of the tests once, single-threaded and outside the checker, so that the JDK and library
 * classes they use (java.time's zone tables, exception classes, lock and map internals) are initialised before the
 * first explored execution. A class initialiser that runs inside the first execution only makes the event-structure
 * checker fail its replay ("Expected to replay event ... Alloc(KeyValueHolder)", first run of
 * FindingKeyedReturnInvalidateTest).
 */
@Synchronized
fun warmUpPools() {
    if (warmedUp) return
    warmedUp = true
    val c = LiveCounter(100)
    val gop = GenericObjectPool(ResFactory(c), poolConfig(maxTotal = 1, maxIdle = 0))
    val a = gop.borrowObject()
    runCatching { gop.borrowObject() }
    gop.returnObject(a)
    runCatching { gop.returnObject(a) }
    runCatching { gop.invalidateObject(a) }
    val gop2 = GenericObjectPool(ResFactory(c), poolConfig(maxTotal = 2, maxIdle = -1))
    val b = gop2.borrowObject()
    gop2.returnObject(b)
    gop2.addObject()
    gop2.invalidateObject(gop2.borrowObject())
    gop2.clear()
    gop2.numIdle
    val k = Key(2)
    val k1 = GenericKeyedObjectPool(KeyedResFactory(c), keyedPoolConfig(maxTotal = -1, maxTotalPerKey = 1, maxIdlePerKey = 0))
    val x = k1.borrowObject(k)
    runCatching { k1.borrowObject(k) }
    k1.returnObject(k, x)
    runCatching { k1.returnObject(k, x) }
    runCatching { k1.invalidateObject(k, x) }
    val k2 = GenericKeyedObjectPool(KeyedResFactory(c), keyedPoolConfig(maxTotal = 2, maxTotalPerKey = 2, maxIdlePerKey = -1))
    val y = k2.borrowObject(k)
    k2.returnObject(k, y)
    k2.addObject(k)
    k2.invalidateObject(k, k2.borrowObject(k))
    k2.clear(k)
    k2.numIdle
    // create() at maxTotal with an idle object of another key runs clearOldest().
    val k3 = GenericKeyedObjectPool(KeyedResFactory(c), keyedPoolConfig(maxTotal = 1, maxTotalPerKey = 1, maxIdlePerKey = -1))
    k3.returnObject(k, k3.borrowObject(k))
    k3.borrowObject(Key(3))
}
