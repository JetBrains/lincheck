// Tool gap probe: are VarHandle.storeStoreFence() and VarHandle.loadLoadFence() modelled?
// Caffeine's generated nodes publish a value with `VALUE.setRelease(..); VarHandle.storeStoreFence()` and
// then store a timestamp with setOpaque; readers load the timestamp with getOpaque, call
// VarHandle.loadLoadFence() (BoundedLocalCache.hasExpired) and then load the value with getAcquire.
// With the fences in place a reader that sees the new timestamp must see the new value: (stamp, value) = (1, 0)
// is impossible. The same program is run without fences (the outcome must be allowed, otherwise the probe
// proves nothing) and with releaseFence()/acquireFence(), which are at least as strong.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import kotlin.concurrent.thread

class StampedBox { @JvmField var value = 0; @JvmField var stamp = 0 }

object StampedBoxHandles {
    val VALUE: VarHandle = MethodHandles.lookup().findVarHandle(StampedBox::class.java, "value", Int::class.javaPrimitiveType)
    val STAMP: VarHandle = MethodHandles.lookup().findVarHandle(StampedBox::class.java, "stamp", Int::class.javaPrimitiveType)
}

class ToolGapStoreStoreFenceTest {
    private fun outcomes(model: Model, storeFence: () -> Unit, loadFence: () -> Unit): Set<Pair<Int, Int>> {
        val e = explore(model) {
            val box = StampedBox()
            var stamp = -1
            var value = -1
            val writer = thread {
                StampedBoxHandles.VALUE.setRelease(box, 1)
                storeFence()
                StampedBoxHandles.STAMP.setOpaque(box, 1)
            }
            val reader = thread {
                stamp = StampedBoxHandles.STAMP.getOpaque(box) as Int
                loadFence()
                value = StampedBoxHandles.VALUE.getAcquire(box) as Int
            }
            writer.join(); reader.join()
            stamp to value
        }
        println(e)
        check(e.exhausted && e.failure == null && e.exceptions.isEmpty()) { "exploration failed" }
        return e.distinctValues
    }

    private val weak = 1 to 0

    private fun check(model: Model) {
        val none = outcomes(model, { }, { })
        val releaseAcquire = outcomes(model, { VarHandle.releaseFence() }, { VarHandle.acquireFence() })
        val storeStoreLoadLoad = outcomes(model, { VarHandle.storeStoreFence() }, { VarHandle.loadLoadFence() })
        println("$model: (stamp, value) = (1, 0) allowed without fences: ${weak in none}")
        println("$model: (stamp, value) = (1, 0) allowed with releaseFence/acquireFence: ${weak in releaseAcquire}")
        println("$model: (stamp, value) = (1, 0) allowed with storeStoreFence/loadLoadFence: ${weak in storeStoreLoadLoad}")
        check(weak !in releaseAcquire) { "releaseFence/acquireFence do not forbid (1, 0)" }
        check(weak !in storeStoreLoadLoad) { "storeStoreFence/loadLoadFence do not forbid (1, 0)" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}
