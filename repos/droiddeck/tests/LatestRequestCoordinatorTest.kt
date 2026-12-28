// DroidDeck @0b822d4f — com.droiddeck.launcher.session.LatestRequestCoordinator
// (app/src/main/java/com/droiddeck/launcher/session/LatestRequestCoordinator.kt, copied unmodified into kotlin-src/).
//
// A "latest request wins" coordinator: submit(value) records the newest request (a new generation when the value
// differs from the previous one, line 13) and answers whether the caller must start the single drain worker
// (lines 15-20); takeLatest() hands the pending request to the worker and, when there is none, ends the worker's turn
// (lines 23-28, line 26); isLatest(request) tells the UI whether a result is still current (lines 30-32).
// Every method is one synchronized(lock) block. Checked here for linearizability against the class itself.
import com.droiddeck.launcher.session.LatestRequestCoordinator
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "value", gen = IntGen::class, conf = "2:4")
@Param(name = "gen", gen = IntGen::class, conf = "0:3")
class LatestRequestCoordinatorTest {
    private val c = LatestRequestCoordinator<Int>()

    @Operation fun submit(@Param(name = "value") v: Int): Boolean = c.submit(v)

    @Operation fun takeLatest(): String? = c.takeLatest()?.let { "g${it.generation}:${it.value}" }

    // isLatest compares only the generation (line 31); the value of the probe request is irrelevant.
    @Operation fun isLatest(@Param(name = "gen") g: Int): Boolean =
        c.isLatest(LatestRequestCoordinator.Request(g.toLong(), 0))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
