// Mindustry @19a0f40d — Pathfinder.getTargetTile on the main thread sees a flow field that the pathfinding thread
// has marked initialized, but reads its weight array as null and throws a NullPointerException.
// registerPath -> Flowfield.setup() stores weights, searches and completeWeights and then the plain boolean
// `initialized = true` (Pathfinder.java:657-661). getTargetTile checks `path.initialized` (plain, line 387) and then
// reads `path.weights` (plain, line 407) and indexes it (line 411). No happens-before edge links the two threads
// at that point, so the main thread may see the new flag together with the old (null) array reference.
package mindustry.ai

import mindustry.game.Team
import mindustry.world.Tile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPathfinderUninitializedWeightsTest {
    private val fieldType = PathfinderFixture.fieldType
    private val pf = PathfinderFixture.newPathfinder()
    private val tile = Tile(1, 0)
    private var field: Pathfinder.Flowfield? = null

    @Operation(nonParallelGroup = "main")
    fun request() {
        field = pf.getField(Team.sharded, Pathfinder.costGround, fieldType)
    }

    @Operation(nonParallelGroup = "main")
    fun nextTile(): String {
        val f = field ?: return "no field"
        return if (pf.getTargetTile(tile, f) === tile) "stay" else "move"
    }

    @Operation(nonParallelGroup = "pathfinder")
    fun step() {
        pf.queue.run()
    }

    // The main thread has created the field (its registration is queued); the pathfinding thread registers it
    // while a unit on the main thread asks for its next tile.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingPathfinderUninitializedWeightsTest::request) }
                parallel {
                    thread { actor(FindingPathfinderUninitializedWeightsTest::step) }
                    thread { actor(FindingPathfinderUninitializedWeightsTest::nextTile) }
                }
                post { actor(FindingPathfinderUninitializedWeightsTest::nextTile) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
