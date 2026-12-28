// Store buffering with a full fence between the write and the read in both threads:
// (0, 0) must be impossible. Compares VarHandle.fullFence() with sun.misc.Unsafe.fullFence().
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.invoke.VarHandle
import kotlin.concurrent.thread

class FenceCell { @JvmField var x = 0; @JvmField var y = 0 }

class FenceProbeTest {
    private fun sb(fence: () -> Unit): Set<Pair<Int, Int>> {
        val e = explore(Model.JMM) {
            val c = FenceCell()
            var r1 = -1
            var r2 = -1
            val t1 = thread { c.x = 1; fence(); r1 = c.y }
            val t2 = thread { c.y = 1; fence(); r2 = c.x }
            t1.join(); t2.join()
            r1 to r2
        }
        println(e)
        assertTrue(e.exhausted)
        return e.distinctValues
    }

    @Test fun noFence() = assertTrue((0 to 0) in sb { })
    @Test fun varHandleFullFence() = assertFalse((0 to 0) in sb { VarHandle.fullFence() })
    @Test fun unsafeFullFence() = assertFalse((0 to 0) in sb { Handles.UNSAFE.fullFence() })
}
