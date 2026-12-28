// libGDX 1.14.2 — AssetManager + AssetLoadingTask: the main thread drives loading with update() and may unload an
// asset at any time; the manager's loading thread runs AssetLoadingTask.call() (dependencies, then loadAsync). The
// two threads meet in the synchronized manager methods and in the volatile fields of AssetLoadingTask
// (AssetLoadingTask.java:42-49). Main-thread operations are bound to the non-parallel group "main" (the manager is
// driven from the render thread), the loading thread's step to the group "loader". Random scenarios plus one custom
// scenario (both threads work on the dependency of "a" while the main thread polls); the unload race has its own
// test, FindingAssetManagerUnloadDuringDependenciesTest.
package com.badlogic.gdx.assets

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AssetManagerLoadingTest {
    private val m = ManagedAssets()

    @Operation(nonParallelGroup = "main")
    fun load() {
        m.ensureLoaders()
        m.manager.load("a", ParentAsset::class.java)
    }

    @Operation(nonParallelGroup = "main")
    fun update(): Boolean = m.manager.update()

    @Operation(nonParallelGroup = "main")
    fun unload() = m.manager.unload("a")

    @Operation(nonParallelGroup = "main")
    fun isFinished(): Boolean = m.manager.isFinished

    /** What the manager holds: "a" and "b" loaded or not, and the number of queued assets. */
    @Operation(nonParallelGroup = "main")
    fun state(): String = "a=${m.manager.isLoaded("a")} b=${m.manager.isLoaded("b")} queued=${m.manager.queuedAssets}"

    /** The loading thread: runs the oldest submitted AssetLoadingTask.call(). */
    @Operation(nonParallelGroup = "loader")
    fun work(): Boolean = m.executor.runNext()

    private fun options() = LincheckSettings {
        // getLoader iterates a loader map of 64 slots (ObjectMap.entries(), AssetManager.java:345) on both threads:
        // above the default loop bound of 50, and longer than the classic checker's forced switch every 10 iterations.
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
            addCustomScenario {
                initial { actor(AssetManagerLoadingTest::load); actor(AssetManagerLoadingTest::update) }
                parallel {
                    thread {
                        actor(AssetManagerLoadingTest::update)
                        actor(AssetManagerLoadingTest::update)
                        actor(AssetManagerLoadingTest::update)
                    }
                    thread { actor(AssetManagerLoadingTest::work); actor(AssetManagerLoadingTest::work) }
                }
                post { actor(AssetManagerLoadingTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AssetManagerWarmUp }
    }
}
