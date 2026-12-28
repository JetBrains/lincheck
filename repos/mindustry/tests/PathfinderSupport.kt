// Mindustry @19a0f40d — shared fixture of the Pathfinder tests.
// The tests live in package mindustry.ai to reach the package-private members the pathfinding thread uses:
// Pathfinder.queue (the TaskQueue that Pathfinder.run drains, Pathfinder.java:330) and the cached map size
// Pathfinder.wwidth / wheight (Pathfinder.java:32), which the game sets on WorldLoadEvent (lines 121-122).
package mindustry.ai

import arc.Application
import arc.ApplicationListener
import arc.Core
import arc.Events
import arc.func.Prov
import arc.struct.IntSeq
import arc.struct.Seq
import mindustry.Vars
import mindustry.core.World
import mindustry.game.Team
import mindustry.world.Tile

/**
 * A flow field towards cell 0: the shape of a mod's own field type, registered with `Pathfinder.fieldTypes.add(...)`
 * like the built-in `EnemyCoreField` (Pathfinder.java:40-42), whose target lookup needs a loaded map.
 */
class TargetZeroField : Pathfinder.Flowfield() {
    override fun getPositions(out: IntSeq) {
        out.add(0)
    }
}

/**
 * Stand-in for `Core.app`. `post` drops the task: in the game the posted task (`mainList.add(path)`,
 * Pathfinder.java:484) runs on the main thread at a later frame, so the main thread may call `getTargetTile`
 * before it — which is exactly what the scenarios model. Nothing in the tested code path depends on that task.
 */
class DroppingApp : Application {
    private val listeners = Seq<ApplicationListener>()
    override fun getListeners(): Seq<ApplicationListener> = listeners
    override fun getType(): Application.ApplicationType = Application.ApplicationType.headless
    override fun getClipboardText(): String? = null
    override fun setClipboardText(text: String?) {}
    override fun post(runnable: Runnable) {}
    override fun exit() {}
}

/**
 * Global state the pathfinder reads, set once per JVM: `Core.app`, an empty `Vars.world` (no tiles, so
 * `world.tile(x, y)` is `null` and `getTargetTile` never moves a unit), a 3 x 1 map size, and the field type.
 * The warm-up runs the whole scenario once, outside the checkers, so that every class is loaded beforehand.
 */
object PathfinderFixture {
    @JvmField val fieldType: Int

    init {
        Core.app = DroppingApp()
        Vars.world = World()
        Pathfinder.wwidth = 3
        Pathfinder.wheight = 1
        Pathfinder.fieldTypes.add(Prov<Pathfinder.Flowfield> { TargetZeroField() })
        fieldType = Pathfinder.fieldTypes.size - 1

        val pf = Pathfinder()
        val field = pf.getField(Team.sharded, Pathfinder.costGround, fieldType)
        pf.getTargetTile(Tile(1, 0), field)
        pf.queue.run()
        pf.getTargetTile(Tile(1, 0), field)
        Events.clear()
    }

    /**
     * A fresh pathfinder. Its constructor registers six listeners in Arc's global `Events` registry
     * (Pathfinder.java:116-213); the registry is emptied first, so that every invocation starts from the same
     * global state and the listeners (which hold the pathfinder) do not pile up across invocations.
     */
    fun newPathfinder(): Pathfinder {
        Events.clear()
        return Pathfinder()
    }
}
