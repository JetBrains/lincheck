// Ghidra master @89a3e1f6 (upstream sources) — ghidra.util.datastruct.CopyOnWriteWeakSet, created through the public
// factory WeakDataStructureFactory.createCopyOnWriteWeakSet() ("Use when iterations outweigh mutations").
// The mutators are synchronized and replace the set's storage with a fresh WeakHashMap copy, published by a plain
// store into the non-volatile field WeakSet.weakHashStorage (CopyOnWriteWeakSet.java:58-61, WeakSet.java:36).
// contains(), size(), isEmpty() and iterator() are NOT synchronized and read that plain field (lines 51-97).
// Category 2 of GUIDE §3a: a mutable object (the WeakHashMap and its table) published through a plain field.
// The elements are cached Integers, which stay strongly reachable, so the weak references are never cleared.
import ghidra.util.datastruct.WeakDataStructureFactory
import ghidra.util.datastruct.WeakSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "e", gen = IntGen::class, conf = "2:3")
class CopyOnWriteWeakSetTest {
    private val set: WeakSet<Int> = WeakDataStructureFactory.createCopyOnWriteWeakSet()

    @Operation fun add(@Param(name = "e") e: Int): Boolean = set.add(e)
    @Operation fun remove(@Param(name = "e") e: Int): Boolean = set.remove(e)
    @Operation fun contains(@Param(name = "e") e: Int): Boolean = set.contains(e)
    @Operation fun size(): Int = set.size

    /** Iterates the set once; returns 100 × (elements seen) + bit mask of the elements seen. */
    @Operation fun snapshot(): Int {
        var n = 0
        var mask = 0
        for (x in set) {
            n++
            mask = mask or (1 shl x)
        }
        return n * 100 + mask
    }

    // Random scenarios, plus the suspected shape: a reader that finds the element added by a concurrent add(2)
    // must also count it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(CopyOnWriteWeakSetTest::add, 2) }
                    thread {
                        actor(CopyOnWriteWeakSetTest::contains, 2)
                        actor(CopyOnWriteWeakSetTest::size)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialise WeakSet (its static WARN_ON_ANONYMOUS_VALUE reads SystemUtilities) and WeakHashMap outside the
        // analysed code.
        init { WeakDataStructureFactory.createCopyOnWriteWeakSet<Int>().add(2) }
    }
}
