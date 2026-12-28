// Write-to-read causality through a third thread:
//   T0: v = 1 (plain)      T1: r1 = v (plain); if (r1 == 1) p = 1 (volatile)      T2: r2 = p (volatile); r3 = v (plain)
// Outcome (r1, r2, r3) = (1, 1, 0): T2 learns through p that T1 saw v == 1, and then reads v == 0.
// JAM21 (herd7) forbids it: a read-from edge is part of its visibility order in every access mode.
// The happens-before definition of JLS 17.4 allows it: T0's plain write is ordered before nothing.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import kotlin.concurrent.thread

class WrcCell { @JvmField var v = 0; @JvmField @Volatile var p = 0; @JvmField var q = 0 }

object WrcHandles {
    val V: VarHandle = MethodHandles.lookup().findVarHandle(WrcCell::class.java, "v", Int::class.javaPrimitiveType)
    val Q: VarHandle = MethodHandles.lookup().findVarHandle(WrcCell::class.java, "q", Int::class.javaPrimitiveType)
}

class WrcProbeTest {
    private fun outcomes(model: Model, block: () -> Triple<Int, Int, Int>): Set<Triple<Int, Int, Int>> {
        val e = explore(model, block = block)
        println(e)
        assertTrue(e.exhausted)
        assertNull(e.failure)
        return e.distinctValues
    }

    private fun plainFields(model: Model) = outcomes(model) {
        val c = WrcCell()
        var r1 = -1; var r2 = -1; var r3 = -1
        val t0 = thread { c.v = 1 }
        val t1 = thread { r1 = c.v; if (r1 == 1) c.p = 1 }
        val t2 = thread { r2 = c.p; r3 = c.v }
        t0.join(); t1.join(); t2.join()
        Triple(r1, r2, r3)
    }

    /** The same with every access to v in opaque mode. */
    private fun opaque(model: Model) = outcomes(model) {
        val c = WrcCell()
        var r1 = -1; var r2 = -1; var r3 = -1
        val t0 = thread { WrcHandles.V.setOpaque(c, 1) }
        val t1 = thread { r1 = WrcHandles.V.getOpaque(c) as Int; if (r1 == 1) c.p = 1 }
        val t2 = thread { r2 = c.p; r3 = WrcHandles.V.getOpaque(c) as Int }
        t0.join(); t1.join(); t2.join()
        Triple(r1, r2, r3)
    }

    /** The same with release/acquire instead of volatile for the flag. */
    private fun releaseAcquire(model: Model) = outcomes(model) {
        val c = WrcCell()
        var r1 = -1; var r2 = -1; var r3 = -1
        val t0 = thread { c.v = 1 }
        val t1 = thread { r1 = c.v; if (r1 == 1) WrcHandles.Q.setRelease(c, 1) }
        val t2 = thread { r2 = WrcHandles.Q.getAcquire(c) as Int; r3 = c.v }
        t0.join(); t1.join(); t2.join()
        Triple(r1, r2, r3)
    }

    private val weak = Triple(1, 1, 0)

    @Test fun plainSc() = assertFalse(weak in plainFields(Model.SC))
    @Test fun plainJmm() = println("WRC plain under JMM: weak outcome allowed = ${weak in plainFields(Model.JMM)}")
    @Test fun opaqueJmm() = println("WRC opaque under JMM: weak outcome allowed = ${weak in opaque(Model.JMM)}")
    @Test fun releaseAcquireJmm() = println("WRC release/acquire under JMM: weak outcome allowed = ${weak in releaseAcquire(Model.JMM)}")
}
