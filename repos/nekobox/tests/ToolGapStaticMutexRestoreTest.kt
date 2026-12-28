// Tool gap G2 (run 3, nekobox), reduced without NekoBox code: a kotlinx.coroutines Mutex(true) in a static field,
// unlocked by one thread while another waits for it in runBlocking { withLock {} } (the shape of PackageCache.loaded,
// PackageCache.kt:23, 34, 78-82), and relocked by every test instance with tryLock(). Under the classic checker the
// first NekoBox test reported "IllegalStateException: unexpected: <TAKEN>" from SemaphoreImpl.tryResumeAcquire and a
// hung unlock(): the waiter took a PERMIT left in cell 0 of the semaphore queue by an earlier invocation while the
// queue indices said the cell was new (out/logs/FindingPackageCacheEarlyReturnTest.classic.run1-static-mutex.log).
// Three variants, each one custom scenario `unlock || wait` under the classic checker, run in one JVM:
//   StaticGate      - the static Mutex, a sequential specification that never touches it;
//   StaticGateSpec  - the static Mutex, a sequential specification that also locks and unlocks it (without
//                     blocking), as the verifier's run of the PackageCache test class did;
//   FreshGate       - control: a Mutex per test instance.
// The method prints one VARIANT line per variant and fails if any variant failed.
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import kotlin.reflect.KFunction

object StaticGateHolder {
    val gate = Mutex(true)
}

/** A second static Mutex, so that the StaticGateSpec variant does not inherit the state of the first variant. */
object StaticGateHolder2 {
    val gate = Mutex(true)
}

/** Sequential specification that never blocks: the gate opens, then a waiter passes. */
class GateSpec {
    fun open() {}
    fun pass(): Int = 1
}

/** Like [GateSpec], but it uses the static Mutex the way a sequential run of the test class would. */
class StaticGateTouchingSpec {
    init {
        StaticGateHolder2.gate.tryLock()
    }

    fun open() {
        if (StaticGateHolder2.gate.isLocked) StaticGateHolder2.gate.unlock()
    }

    fun pass(): Int {
        if (StaticGateHolder2.gate.tryLock()) StaticGateHolder2.gate.unlock()
        return 1
    }
}

class StaticGate {
    init {
        StaticGateHolder.gate.tryLock()
    }

    @Operation fun open() = StaticGateHolder.gate.unlock()
    @Operation fun pass(): Int = runBlocking { StaticGateHolder.gate.withLock { 1 } }
}

class StaticGateSpec {
    init {
        StaticGateHolder2.gate.tryLock()
    }

    @Operation fun open() = StaticGateHolder2.gate.unlock()
    @Operation fun pass(): Int = runBlocking { StaticGateHolder2.gate.withLock { 1 } }
}

class FreshGate {
    private val gate = Mutex(true)

    @Operation fun open() = gate.unlock()
    @Operation fun pass(): Int = runBlocking { gate.withLock { 1 } }
}

class ToolGapStaticMutexRestoreTest {
    private fun options(spec: Class<*>, open: KFunction<*>, pass: KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            sequentialSpecification = spec
            addCustomScenario {
                parallel {
                    thread { actor(open) }
                    thread { actor(pass) }
                }
            }
        }
    }

    @Test fun classic() {
        val variants = listOf(
            Triple("StaticGate", StaticGate::class.java, options(GateSpec::class.java, StaticGate::open, StaticGate::pass)),
            Triple("StaticGateSpec", StaticGateSpec::class.java,
                options(StaticGateTouchingSpec::class.java, StaticGateSpec::open, StaticGateSpec::pass)),
            Triple("FreshGate", FreshGate::class.java, options(GateSpec::class.java, FreshGate::open, FreshGate::pass)),
        )
        val failed = mutableListOf<String>()
        for ((name, cls, settings) in variants) {
            val outcome = try {
                Lincheck.runConcurrentTest(settings, cls)
                "PASS"
            } catch (t: Throwable) {
                failed += name
                "FAIL " + (t.message ?: t.toString()).lineSequence().filter { it.isNotBlank() }.take(12).joinToString(" / ")
            }
            println("VARIANT $name classic $outcome")
        }
        check(failed.isEmpty()) { "failed variants $failed" }
    }
}
