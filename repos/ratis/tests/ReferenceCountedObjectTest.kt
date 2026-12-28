// Apache Ratis 3.3.1 — ReferenceCountedObject built with a fixed value (Builder.setValue -> ValueWrapper):
// retain/release/get on one AtomicInteger updated with getAndUpdate (count n >= 1 retained, 0 never retained,
// -1 completely released), and the idempotent closer returned by retainAndReleaseOnClose (an AtomicBoolean CAS).
// The closer created in the constructor holds the first reference, so the count starts at 1.
// The closer has one owner (try-with-resources in Ratis): close/closerGet run in one thread of the parallel part.
// Two concurrent close() calls are the subject of FindingCloserConcurrentCloseTest: the second returns before the
// first has released (by design, see RESULT.md F1), which the first run of this class stopped at.
import org.apache.ratis.util.ReferenceCountedObject
import org.apache.ratis.util.function.UncheckedAutoCloseableSupplier
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ReferenceCountedObjectTest {
    private val rc: ReferenceCountedObject<String> = ReferenceCountedObject.newBuilder<String>().setValue("v").build()
    private val closer: UncheckedAutoCloseableSupplier<String> = rc.retainAndReleaseOnClose()

    @Operation
    fun retain(): String = try { rc.retain() } catch (e: IllegalStateException) { e.message ?: "ISE" }

    @Operation
    fun release(): String = try {
        if (rc.release()) "completely released" else "released"
    } catch (e: IllegalStateException) {
        e.message ?: "ISE"
    }

    @Operation
    fun get(): String = try { rc.get() } catch (e: IllegalStateException) { e.message ?: "ISE" }

    @Operation(nonParallelGroup = "owner")
    fun close(): String = try { closer.close(); "closed" } catch (e: IllegalStateException) { e.message ?: "ISE" }

    @Operation(nonParallelGroup = "owner")
    fun closerGet(): String = try { closer.get() } catch (e: IllegalStateException) { e.message ?: "ISE" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // The owner closes (releasing the closer's reference) while another thread releases the same count 1.
            addCustomScenario {
                parallel {
                    thread { actor(ReferenceCountedObjectTest::close); actor(ReferenceCountedObjectTest::closerGet) }
                    thread { actor(ReferenceCountedObjectTest::release); actor(ReferenceCountedObjectTest::get) }
                }
                post { actor(ReferenceCountedObjectTest::close); actor(ReferenceCountedObjectTest::get) }
            }
            // Count 2: two releases race with a retain and a get; exactly one release may report "completely".
            addCustomScenario {
                initial { actor(ReferenceCountedObjectTest::retain) }
                parallel {
                    thread { actor(ReferenceCountedObjectTest::release); actor(ReferenceCountedObjectTest::retain) }
                    thread { actor(ReferenceCountedObjectTest::close); actor(ReferenceCountedObjectTest::get) }
                }
                post { actor(ReferenceCountedObjectTest::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads the builder, the wrapper and the update lambdas once, outside the model checker.
        init {
            val warm = ReferenceCountedObject.newBuilder<String>().setValue("w").build()
            val c = warm.retainAndReleaseOnClose()
            warm.retain()
            check(warm.get() == "w" && !warm.release())
            c.close(); c.close()
            check(runCatching { warm.get() }.isFailure)
        }
    }
}
