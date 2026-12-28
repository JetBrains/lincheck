// Shared helpers of the cache2k tests.
// The tests live in org.cache2k.core so that StampedHashTest can use the hash table and Entry the way HeapCache does.
package org.cache2k.core

import org.cache2k.Cache
import org.cache2k.Cache2kBuilder
import org.cache2k.operation.TimeReference
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

/** A clock that never moves (no wall-clock time in the checked code). */
class FixedTime : TimeReference.Milliseconds() {
    override fun ticks(): Long = 1_000_000L
    override fun sleep(ticks: Long) {}
}

/** Runs the cache's asynchronous tasks in the calling thread, so that the test controls every thread. */
class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/** The function of computeIfAbsent as a named class instead of a capturing lambda. */
class ConstantFunction(private val value: Int) : Function<Int, Int> {
    override fun apply(key: Int): Int = value
}

object Cache2kSupport {
    private val counter = AtomicInteger()

    /**
     * An eternal cache with Integer keys (cache2k builds an IntHeapCache for them) and statistics disabled.
     * Every cache gets its own name: the default cache manager rejects a second active cache of the same name.
     */
    fun cache(capacity: Long): Cache<Int, Int> =
        Cache2kBuilder.of(Int::class.javaObjectType, Int::class.javaObjectType)
            .name("hunt-" + counter.incrementAndGet())
            .entryCapacity(capacity)
            .eternal(true)
            .disableStatistics(true)
            .timeReference(FixedTime())
            .executor(DirectExecutor())
            .build()
}

/**
 * Loads and initialises cache2k on the plain JVM before the model checker starts:
 * the provider, the default cache manager, the configuration provider and the static fields of the core classes.
 */
object Cache2kWarmUp {
    init {
        for (capacity in listOf(100L, 1L)) {
            val c = Cache2kSupport.cache(capacity)
            c.put(130, 1); c.put(194, 2); c.put(258, 3)
            c.peek(130); c.containsKey(194); c.putIfAbsent(322, 1)
            c.computeIfAbsent(386, ConstantFunction(4)); c.peekAndPut(130, 5)
            c.containsAndRemove(194); c.remove(258)
            c.close()
        }
        val hash = StampedHash<Int, Int>(null)
        println("cache2k warm-up: StampedHash segmentMaxFill=${hash.segmentMaxFill} entryCapacity=${hash.entryCapacity}")
    }

    fun ensure() {}
}
