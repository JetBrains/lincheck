// Apache Ratis 3.3.1 — ReferenceCountedObject.retainAndReleaseOnClose: of two concurrent close() calls on the same
// closer, the one that loses the `closed` CAS returns at once, before the winner's release() has decremented the
// count; a get() after that close() still sees the object retained. Sequentially, any order of the two closes
// releases the only reference before the second close() returns, so the get() must throw.
import org.apache.ratis.util.ReferenceCountedObject
import org.apache.ratis.util.function.UncheckedAutoCloseableSupplier
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCloserConcurrentCloseTest {
    private val rc: ReferenceCountedObject<String> = ReferenceCountedObject.newBuilder<String>().setValue("v").build()
    private val closer: UncheckedAutoCloseableSupplier<String> = rc.retainAndReleaseOnClose()

    @Operation
    fun get(): String = try { rc.get() } catch (e: IllegalStateException) { e.message ?: "ISE" }

    @Operation
    fun close(): String = try { closer.close(); "closed" } catch (e: IllegalStateException) { e.message ?: "ISE" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingCloserConcurrentCloseTest::close) }
                    thread { actor(FindingCloserConcurrentCloseTest::close); actor(FindingCloserConcurrentCloseTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ReferenceCountedObject.newBuilder<String>().setValue("w").build()
            val c = warm.retainAndReleaseOnClose()
            c.close(); c.close()
            check(runCatching { warm.get() }.isFailure)
        }
    }
}
