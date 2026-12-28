// Shared helpers of the Micronaut core tests.
import io.micronaut.core.execution.DelayedExecutionFlow
import io.micronaut.core.util.CopyOnWriteMap
import io.micronaut.core.util.SupplierUtil
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap
import java.util.function.BiConsumer
import java.util.function.Function
import java.util.function.Supplier

/** A mapping function that ignores the key and returns [value] (a class, not a lambda, so nothing is captured). */
class ConstFn(private val value: Int) : Function<Int, Int> {
    override fun apply(key: Int): Int = value
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts:
 * static state (the drain-status enum, the discarding queue and listener of `ConcurrentLinkedHashMap`,
 * the empty map of `CopyOnWriteMap`, the SLF4J logger of `DelayedExecutionFlowImpl`) is class-loading work,
 * not part of what is tested.
 */
object MicronautWarmUp {
    init {
        val clhm = ConcurrentLinkedHashMap.Builder<Int, Int>().maximumWeightedCapacity(1).build()
        clhm.put(2, 2); clhm.put(3, 3); clhm[3]; clhm.putIfAbsent(3, 4); clhm.replace(3, 5); clhm.replace(3, 5, 6)
        clhm.computeIfAbsent(4, ConstFn(4)); clhm.computeIfAbsent(4, ConstFn(5)); clhm.remove(4, 4); clhm.remove(3)
        clhm.size; clhm.weightedSize()

        val cow = CopyOnWriteMap.create<Int, Int>(100)
        cow.put(2, 2); cow[2]; cow.putIfAbsent(2, 3); cow.computeIfAbsent(3, ConstFn(3)); cow.replace(3, 4)
        cow.remove(3, 4); cow.remove(2); cow.size

        SupplierUtil.memoized(Supplier { 1 }).get()
        SupplierUtil.memoizedNonEmpty(Supplier { 1 }).get()

        val flow = DelayedExecutionFlow.create<Int>()
        flow.map(TimesTen()).onComplete(BiConsumer<Int?, Throwable?> { _, _ -> })
        flow.tryComplete(2)
        flow.tryCompleteValue()
        val flow2 = DelayedExecutionFlow.create<Int>()
        flow2.complete(3)
        flow2.map(TimesTen()).tryCompleteValue()
    }

    fun ensure() {}
}
