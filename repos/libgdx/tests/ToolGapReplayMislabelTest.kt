// Tool gap G2 (verifier's reproducer): the custom scenario of AssetManagerLoadingTest with the default loop bound.
// Under `sc` the loading thread's 64-slot scan of the loader map (ObjectMap$MapIterator.findNextIndex, reached from
// AssetManager.getLoader, AssetManager.java:345) in the parallel part crosses loopBound 50 and the execution is reported
// as hung (G1, the open remainder of L32). The trace-collecting replay of that execution does not hang and completes;
// the L29 fallback then prints the replay's results first, under "= Invalid execution results =" with "The following
// interleaving leads to the error", although those results are never checked and are linearizable.
package com.badlogic.gdx.assets

import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapReplayMislabelTest {
    private val m = ManagedAssets()

    @Operation(nonParallelGroup = "main")
    fun load() {
        m.ensureLoaders()
        m.manager.load("a", ParentAsset::class.java)
    }

    @Operation(nonParallelGroup = "main")
    fun update(): Boolean = m.manager.update()

    @Operation(nonParallelGroup = "main")
    fun state(): String = "a=${m.manager.isLoaded("a")} b=${m.manager.isLoaded("b")} queued=${m.manager.queuedAssets}"

    @Operation(nonParallelGroup = "loader")
    fun work(): Boolean = m.executor.runNext()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(ToolGapReplayMislabelTest::load); actor(ToolGapReplayMislabelTest::update) }
                parallel {
                    thread {
                        actor(ToolGapReplayMislabelTest::update)
                        actor(ToolGapReplayMislabelTest::update)
                        actor(ToolGapReplayMislabelTest::update)
                    }
                    thread { actor(ToolGapReplayMislabelTest::work); actor(ToolGapReplayMislabelTest::work) }
                }
                post { actor(ToolGapReplayMislabelTest::state) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    companion object {
        init { AssetManagerWarmUp }
    }
}
