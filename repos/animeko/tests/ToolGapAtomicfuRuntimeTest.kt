// Lincheck tool gap: an atomicfu runtime object (kotlinx.atomicfu.AtomicInt / AtomicRef / AtomicLong / AtomicBoolean)
// crashes the experimental checker. Kotlin code that calls `atomic(...)` uses these classes whenever it is compiled
// without the atomicfu compiler plugin, as every upstream source compiled with bin/hunt-javac is.
//
// Lincheck takes the calls for atomic-object accesses (isAtomicFU, common/.../util/AtomicMethods.kt:520-549), but
// getAtomicType (AtomicMethods.kt:554-560) knows only the java.util.concurrent.atomic classes, so
// `getAtomicType(receiver)!!` in getAtomicAccessMemoryLocation (strategy/managed/MemoryLocation.kt:151) throws
// NullPointerException under sc and jmm ("You've caught a bug in Lincheck", or a hang of the other thread). classic passes.
// Seen in this repository on AtomicSingleTaskExecutor (`atomic<Job?>(null)`) and ReuseObjectPool (`atomic(0)`).
//
// inc() || inc(); post: get(). Expected under every checker: 1 and 2 in some order, then 2.
import kotlinx.atomicfu.atomic
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AtomicfuCounter {
    private val n = atomic(0)
    fun inc(): Int = n.incrementAndGet()
    fun get(): Int = n.value
}

class ToolGapAtomicfuRuntimeTest {
    private val c = AtomicfuCounter()

    @Operation fun inc(): Int = c.inc()
    @Operation fun get(): Int = c.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapAtomicfuRuntimeTest::inc) }
                    thread { actor(ToolGapAtomicfuRuntimeTest::inc) }
                }
                post { actor(ToolGapAtomicfuRuntimeTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AtomicfuCounter().run { check(inc() == 1 && get() == 1) } }
    }
}
