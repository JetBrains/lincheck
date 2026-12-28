// commons-pool2 2.13.1 — GenericObjectPool twin of FindingKeyedReturnInvalidateTest: returnObject and
// invalidateObject of the same borrowed object at the same time. Since POOL-419 (2.13.0) returnObject runs under the
// pooled object's monitor and invalidateObject skips an INVALID object, so the object is destroyed once.
// maxIdle = 0, so returnObject destroys the object and invalidateObject's replacement addObject() (POOL-424) is a
// no-op; sequentially the first final borrow creates a new object and the second finds the pool exhausted.
import org.apache.commons.pool2.impl.GenericObjectPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ControlPoolReturnInvalidateTest {
    companion object {
        init { warmUpPools() }
    }

    private val counter = LiveCounter(1)
    private val pool = GenericObjectPool(ResFactory(counter), poolConfig(maxTotal = 1, maxIdle = 0))
    @Volatile private var held: Res? = null

    @Operation
    fun borrow(): String = try {
        val r = pool.borrowObject()
        held = r
        counter.check(r)
    } catch (e: Exception) {
        errorName(e)
    }

    // Which of ret/invalidate reports the conflict (IllegalStateException) is not checked: invalidateObject
    // deliberately skips an object that is already INVALID. The final borrows check what the pool kept.
    @Operation
    fun ret() {
        try { pool.returnObject(held!!) } catch (e: IllegalStateException) {}
    }

    @Operation
    fun invalidate() {
        try { pool.invalidateObject(held!!) } catch (e: IllegalStateException) {}
    }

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
                initial { actor(ControlPoolReturnInvalidateTest::borrow) }
                parallel {
                    thread { actor(ControlPoolReturnInvalidateTest::ret) }
                    thread { actor(ControlPoolReturnInvalidateTest::invalidate) }
                }
                post {
                    actor(ControlPoolReturnInvalidateTest::borrow)
                    actor(ControlPoolReturnInvalidateTest::borrow)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
