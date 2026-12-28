// Mindustry @19a0f40d — Pathfinder: a flow field is created on the main thread, registered on the pathfinding
// thread (registerPath: setup() allocates the weight arrays and sets the plain flag `initialized`, then fills the
// weights), and read on the main thread by getTargetTile, which checks `initialized` and then reads `weights`
// (Pathfinder.java:382-411, 477-495, 654-662). Main-thread operations and pathfinding-thread operations are
// bound to two non-parallel groups, as the Javadoc demands ("Main thread only", "Pathfinding thread only").
package mindustry.ai

import mindustry.game.Team
import mindustry.world.Tile
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class PathfinderFlowfieldTest {
    private val fieldType = PathfinderFixture.fieldType
    private val pf = PathfinderFixture.newPathfinder()
    private val tile = Tile(1, 0)
    private var field: Pathfinder.Flowfield? = null

    /** Main thread: asks for the field; the first call creates it and posts registerPath to the pathfinding thread. */
    @Operation(nonParallelGroup = "main")
    fun request() {
        field = pf.getField(Team.sharded, Pathfinder.costGround, fieldType)
    }

    /** Main thread: the next tile for a unit on tile (1, 0); with no tiles in the world it always stays. */
    @Operation(nonParallelGroup = "main")
    fun nextTile(): String {
        val f = field ?: return "no field"
        return if (pf.getTargetTile(tile, f) === tile) "stay" else "move"
    }

    /** Pathfinding thread: one pass over its task queue, as in Pathfinder.run (line 330). */
    @Operation(nonParallelGroup = "pathfinder")
    fun step() {
        pf.queue.run()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The field exists; its registration runs while a unit asks for its next tile.
            addCustomScenario {
                initial { actor(PathfinderFlowfieldTest::request) }
                parallel {
                    thread { actor(PathfinderFlowfieldTest::step) }
                    thread { actor(PathfinderFlowfieldTest::nextTile) }
                }
                post { actor(PathfinderFlowfieldTest::nextTile) }
            }
            // Creation, registration and use all race.
            addCustomScenario {
                parallel {
                    thread { actor(PathfinderFlowfieldTest::request); actor(PathfinderFlowfieldTest::nextTile) }
                    thread { actor(PathfinderFlowfieldTest::step); actor(PathfinderFlowfieldTest::step) }
                }
                post { actor(PathfinderFlowfieldTest::nextTile) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
