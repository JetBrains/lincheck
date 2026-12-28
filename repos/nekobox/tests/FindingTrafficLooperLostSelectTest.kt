// NekoBox TrafficLooper: two concurrent selectMain() calls both take the previously selected profile as the old one,
// so one of the two new profiles keeps the "proxy" tag for good and its own outbound tag is lost.
// selectMain() runs on Dispatchers.Default, once per selector callback (NativeInterface.kt:90-100) and once in the
// first pass of the loop (TrafficLooper.kt:124-126). Scenario: profile 2 is selected; the user selects profile 3
// and then profile 4, and the two callbacks' coroutines run selectMain at the same time. Then each of the two is
// selected once more, alone; selectorNowFakeTag must be its own outbound tag ("tag3", then "tag4").
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTrafficLooperLostSelectTest {
    private val looper = startedSelectorLooper()

    @Operation fun select(id: Int) = looper.selectMain(id.toLong())

    /** Selects [id] and returns the outbound tag the looper recorded for it (the tag it restores on deselection). */
    @Operation fun reselect(id: Int): String {
        looper.selectMain(id.toLong())
        return looper.selectorNowFakeTag
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingTrafficLooperLostSelectTest::select, 3) }
                    thread { actor(FindingTrafficLooperLostSelectTest::select, 4) }
                }
                post {
                    actor(FindingTrafficLooperLostSelectTest::reselect, 3)
                    actor(FindingTrafficLooperLostSelectTest::reselect, 4)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
