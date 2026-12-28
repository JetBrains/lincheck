// Spotube @8fbb86ea — org.spotube.spotube.core.audioplayer.analysis.TrackAnalysisRepository: stored loudness
// analyses, loaded lazily under a kotlinx Mutex (`records()`, lines 86-97) and written through under it (`put`,
// lines 61-79). The player's gain callback reads them without the lock: `getIfLoaded` (line 52) reads the
// @Volatile snapshot `cachedAnalyses` (lines 40-42: "Lock-free snapshot of loaded analyses for synchronous lookup
// on audio/event threads"), which `put` (line 71) and the first load (line 95) replace with a freshly built map.
// The store holds one analysis ("t2") before the scenario; keys start at 2 (GUIDE-RUN2 §6).
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test
import org.spotube.spotube.core.audioplayer.analysis.AudioAnalysis
import org.spotube.spotube.core.audioplayer.analysis.TrackAnalysisRepository

/** `AnalysisRecord` (TRACK_ANALYSIS_VERSION 2) of "t2" as the repository stores it: durationMs 20. */
private const val STORED_T2 =
    """{"version":2,"sizeBytes":2,"analysis":{"durationMs":20,"integratedLufs":-14.0,"samplePeakDb":-1.0,""" +
        """"musicStartMs":0,"musicEndMs":20,"fadeOutStartMs":null},"analysedAtMs":1}"""

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class TrackAnalysisRepositoryTest {
    private val repo = TrackAnalysisRepository(MemoryPreferencesStore(preferencesOf(stringPreferencesKey("t2") to STORED_T2)))

    /** Stores a new analysis of track [k]: its duration is 1000 * k, so the result names the writer. */
    @Operation suspend fun put(@Param(name = "key") k: Int) {
        repo.put("t$k", k.toLong(), AudioAnalysis(1000L * k, -10.0, -2.0, 0, 1000L * k, null))
    }

    @Operation fun getIfLoaded(@Param(name = "key") k: Int): Long? = repo.getIfLoaded("t$k")?.durationMs

    @Operation suspend fun get(@Param(name = "key") k: Int): Long? = repo.get("t$k")?.durationMs

    @Operation suspend fun preload() = repo.preload()

    // One call per checker, with a long timeout for the first invocation, which instruments the library classes
    // (stepping up the invocation count would re-instrument them at every step).
    // [withPut]: sc/jmm diverge on replay in every scenario with a put, which stamps its record with the wall clock
    // (line 63, `Clock.System.now()`), so they get only the load scenario (out/logs/run2-clock-replay/,
    // tests/ToolGapWallClockReplayTest.kt).
    private fun options(invocations: Int, withPut: Boolean) = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 100_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = invocations
            // Lincheck refuses a post part in a scenario with suspend operations ("Scenario with suspendable
            // methods has non-empty post part": out/logs/run1-post-part/), so each check runs after the writer's
            // own operation, in its thread.
            // A put publishes a new snapshot while the audio thread reads it.
            if (withPut) addCustomScenario {
                parallel {
                    thread {
                        actor(TrackAnalysisRepositoryTest::put, 3)
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 3)
                    }
                    thread {
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 3)
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 2)
                    }
                }
            }
            // The first load publishes the stored analyses while the audio thread reads them.
            addCustomScenario {
                parallel {
                    thread {
                        actor(TrackAnalysisRepositoryTest::preload)
                        actor(TrackAnalysisRepositoryTest::get, 2)
                    }
                    thread {
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 2)
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 2)
                    }
                }
            }
            // Two writers: neither snapshot may lose the other's analysis, nor the stored one.
            if (withPut) addCustomScenario {
                parallel {
                    thread {
                        actor(TrackAnalysisRepositoryTest::put, 3)
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 2)
                    }
                    thread {
                        actor(TrackAnalysisRepositoryTest::put, 2)
                        actor(TrackAnalysisRepositoryTest::getIfLoaded, 3)
                    }
                }
            }
        }
    }

    private fun timed(name: String, check: () -> Unit) {
        printCoroutinesJar()
        val start = System.currentTimeMillis()
        check()
        println("HUNT_STEP $name: passed with $INVOCATIONS invocations per scenario in ${System.currentTimeMillis() - start} ms")
    }

    @Test fun classic() = timed("classic") { Lincheck.runConcurrentTest(options(INVOCATIONS, withPut = true), this::class.java) }

    @Test fun sc() = timed("sc") { options(INVOCATIONS, withPut = false).model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() = timed("jmm") { options(INVOCATIONS, withPut = false).model(Model.JMM).checkOrFail(this::class.java) }
}

private const val INVOCATIONS = 150
