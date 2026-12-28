// vert.x 5.2.3 — io.vertx.core.spi.context.storage.AccessMode.CONCURRENT (ConcurrentAccessMode), the access mode
// behind Context.getLocal / putLocal / removeLocal: `put` is VarHandle.setRelease on the context's locals array,
// `get` is getVolatile, `getOrCreate` is getVolatile + compareAndSet.
// Contract (AccessMode.CONCURRENT): "This access mode provides concurrent access to context local storage with
// thread safety and atomicity."
import io.vertx.core.spi.context.storage.AccessMode
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

class ConcurrentAccessModeTest {
    // The locals array of one context (ContextBase.locals): two context-local slots.
    private val locals = arrayOfNulls<Any>(2)

    @Operation fun put(idx: Int, value: Int) = AccessMode.CONCURRENT.put(locals, idx, value)
    @Operation fun get(idx: Int): Int? = AccessMode.CONCURRENT.get(locals, idx) as Int?
    @Operation fun getOrCreate(idx: Int, value: Int): Int? =
        AccessMode.CONCURRENT.getOrCreate(locals, idx, Supplier<Any> { value }) as Int?

    /** One slot: two getOrCreate calls race with each other and with a put. */
    private fun oneSlot() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ConcurrentAccessModeTest::getOrCreate, 0, 1); actor(ConcurrentAccessModeTest::get, 0) }
                    thread { actor(ConcurrentAccessModeTest::getOrCreate, 0, 2); actor(ConcurrentAccessModeTest::put, 0, 3) }
                }
                post { actor(ConcurrentAccessModeTest::get, 0) }
            }
        }
    }

    /** Two slots: each thread puts its own local and then reads the other one (store buffering shape). */
    private fun twoSlots() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ConcurrentAccessModeTest::put, 0, 1); actor(ConcurrentAccessModeTest::get, 1) }
                    thread { actor(ConcurrentAccessModeTest::put, 1, 2); actor(ConcurrentAccessModeTest::get, 0) }
                }
            }
        }
    }

    private fun scenarios() = listOf("oneSlot" to oneSlot(), "twoSlots" to twoSlots())

    @Test fun classic() = runScenarios(this::class.java, null, scenarios())
    @Test fun sc() = runScenarios(this::class.java, Model.SC, scenarios())
    @Test fun jmm() = runScenarios(this::class.java, Model.JMM, scenarios())

    companion object {
        init {
            // Run every path of ConcurrentAccessMode once on the plain JVM (static initialiser, VarHandle
            // call-site linkage) before a checker is attached.
            val warm = arrayOfNulls<Any>(1)
            AccessMode.CONCURRENT.get(warm, 0)
            AccessMode.CONCURRENT.getOrCreate(warm, 0, Supplier<Any> { 1 })
            AccessMode.CONCURRENT.put(warm, 0, 2)
            AccessMode.CONCURRENT.getOrCreate(warm, 0, Supplier<Any> { 3 })
            AccessMode.CONCURRENT.get(warm, 0)
        }
    }
}
