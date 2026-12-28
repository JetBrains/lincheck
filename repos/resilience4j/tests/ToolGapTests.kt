// Tool gaps of the checkers met while testing resilience4j 2.4.0, reduced to minimal reproducers.
// None of these classes touches resilience4j; see RESULT.md, "Tool gaps and limitations met".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class Pair2(val a: Int, val b: Int)

/**
 * G1 (classic checker). A lost update between AtomicReference.get() and AtomicReference.updateAndGet():
 * the mature checker reports nothing (no switch point before the function-update methods of JDK atomics),
 * the event-structure checker finds it. Expected: classic PASS (wrong), sc FAIL, jmm FAIL.
 */
class ToolGapClassicUpdateAndGetTest {
    private val ref = AtomicReference(Pair2(0, 0))

    @Operation fun setA(a: Int) { val p = Pair2(a, ref.get().b); ref.updateAndGet { p } }
    @Operation fun setB(b: Int) { val p = Pair2(ref.get().a, b); ref.updateAndGet { p } }
    @Operation fun get(): String = ref.get().let { "a=${it.a} b=${it.b}" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapClassicUpdateAndGetTest::setA, 5) }
                    thread { actor(ToolGapClassicUpdateAndGetTest::setB, 7) }
                }
                post { actor(ToolGapClassicUpdateAndGetTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** Control for G1: the same lost update written with AtomicReference.set(). Expected: all three FAIL. */
class ToolGapClassicSetControlTest {
    private val ref = AtomicReference(Pair2(0, 0))

    @Operation fun setA(a: Int) { val p = Pair2(a, ref.get().b); ref.set(p) }
    @Operation fun setB(b: Int) { val p = Pair2(ref.get().a, b); ref.set(p) }
    @Operation fun get(): String = ref.get().let { "a=${it.a} b=${it.b}" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapClassicSetControlTest::setA, 5) }
                    thread { actor(ToolGapClassicSetControlTest::setB, 7) }
                }
                post { actor(ToolGapClassicSetControlTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

class DurationBox { @Volatile var duration: java.time.Duration? = null }

/**
 * G2 (event-structure checker). A fresh object allocated inside non-instrumented JDK code
 * (java.time.Duration.ofSeconds) is written to a field: on replay the checker fails with
 * "Expected to replay event with label ... Write(DurationBox::duration, N) but got Write(DurationBox::duration, M)".
 * Expected: classic PASS, sc FAIL (internal error), jmm FAIL (internal error).
 */
class ToolGapJdkAllocatedValueTest {
    private val box = DurationBox()

    @Operation fun put(seconds: Int) { box.duration = java.time.Duration.ofSeconds(seconds.toLong()) }
    @Operation fun seconds(): Long = box.duration?.seconds ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapJdkAllocatedValueTest::put, 5) }
                    thread { actor(ToolGapJdkAllocatedValueTest::seconds) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

enum class Color { RED, GREEN }

/**
 * G3 (event-structure checker). Reading an element of an array the checker has not registered makes its
 * array-read hook throw NullPointerException (MemoryLocationKt.getArrayAccessMemoryLocation, MemoryLocation.kt:69).
 * The smallest trigger is `SomeEnum.values()[i]` (the array is a clone of the enum's static $VALUES).
 * Expected: classic PASS, sc FAIL (internal NullPointerException), jmm FAIL (the same).
 */
class ToolGapEnumValuesTest {
    @Operation fun pick(i: Int): String = Color.values()[i].name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapEnumValuesTest::pick, 0) }
                    thread { actor(ToolGapEnumValuesTest::pick, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
