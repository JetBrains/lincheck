// libGDX 1.14.2 — AssetManager: update() reports "all loading is finished", and the loading thread then adds a task
// for a dependency of an asset that was unloaded.
// update() has submitted the task of "a" to the loading thread. The loading thread runs AssetLoadingTask.call(): it
// checks `cancel` (AssetLoadingTask.java:62), asks the loader for the dependencies (line 65) and injects them into the
// manager (line 68, AssetManager.injectDependencies -> injectDependency -> addTask, AssetManager.java:489-522). The
// main thread unloads "a" in between: unload() marks the current task cancelled (AssetManager.java:224-231); the
// next update() pops it and returns true (lines 415-424, 570-588). Then the injection lands: the manager has a task
// for "b" again, isFinished() is false, and "b" is loaded by the next update() although its only parent is gone.
// With the loading step atomic, no order gives update() = true followed by isFinished() = false.
package com.badlogic.gdx.assets

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAssetManagerUnloadDuringDependenciesTest {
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

    @Operation(nonParallelGroup = "loader")
    fun work(): Boolean = m.executor.runNext()

    // "a" is queued and its task submitted; the main thread unloads it and updates while the loading thread runs it.
    private fun options() = LincheckSettings {
        // getLoader iterates a loader map of 64 slots (ObjectMap.entries(), AssetManager.java:345) on both threads:
        // above the default loop bound of 50, and longer than the classic checker's forced switch every 10 iterations.
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingAssetManagerUnloadDuringDependenciesTest::load)
                    actor(FindingAssetManagerUnloadDuringDependenciesTest::update)
                }
                parallel {
                    thread {
                        actor(FindingAssetManagerUnloadDuringDependenciesTest::unload)
                        actor(FindingAssetManagerUnloadDuringDependenciesTest::update)
                    }
                    thread { actor(FindingAssetManagerUnloadDuringDependenciesTest::work) }
                }
                post { actor(FindingAssetManagerUnloadDuringDependenciesTest::isFinished) }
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
