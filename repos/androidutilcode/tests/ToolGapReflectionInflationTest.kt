// Tool gap (event-structure checker, sc/jmm): JDK reflection "inflation" inside a replayed execution.
// On JDK 17, Method.invoke runs through a native accessor for the first 15 calls of a Method, counted across all
// executions in the NativeMethodAccessorImpl shared by every copy of the Method, and then generates an accessor class
// (MethodAccessorGenerator) in the middle of whatever execution makes the 16th call. In FindingBusRegisterPostTest
// (BusUtils calls the bus methods through Method.invoke) this happened while sc and jmm replayed an earlier prefix:
// "Check failed" in EventStructure.addObjectAllocationEvent (the generator's ArrayList allocation where the prefix has
// a read), then "Expected to replay event ... but got ..." (out/logs/FindingBusRegisterPostTest.*.default-inflation.log).
// Workaround used: -Dsun.reflect.inflationThreshold=2147483647 (the native accessor is used forever).
// THIS FILE DOES NOT REPRODUCE THE CRASH: it passes under sc. Two attempts were run: v1 (ten reflective calls per
// operation, so the 16th call falls into the first execution: 1000 executions, no error, log
// ToolGapReflectionInflationTest.sc.v1-first-execution.log) and v2, below (two calls per execution, four independent
// reads, so the 16th call falls into the 8th of 17 executions: exhausted, no error, ToolGapReflectionInflationTest.sc.log).
// The exact trigger is narrower than "the 16th call happens during a replay"; it is kept as a record of the attempts.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

class ReflectTarget {
    fun touch() {}
}

object ReflectTargetMethods {
    val touch: Method = ReflectTarget::class.java.getDeclaredMethod("touch")
}

class ToolGapReflectionInflationTest {
    private val target = ReflectTarget()
    private val x0 = AtomicInteger()
    private val x1 = AtomicInteger()
    private val x2 = AtomicInteger()
    private val x3 = AtomicInteger()

    @Operation fun writer() {
        ReflectTargetMethods.touch.invoke(target)
        x0.set(1); x1.set(1); x2.set(1); x3.set(1)
    }

    @Operation fun reader() {
        ReflectTargetMethods.touch.invoke(target)
        x0.get(); x1.get(); x2.get(); x3.get()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapReflectionInflationTest::writer) }
                    thread { actor(ToolGapReflectionInflationTest::reader) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
