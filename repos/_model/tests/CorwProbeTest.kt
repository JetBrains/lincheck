// Overwrite after read:
//   T0: x = 1 (plain)      T1: r = x (plain); if (r == 1) x = 2 (plain)      main: join both; r3 = x
// Outcome (r, r3) = (1, 1): T1 saw x == 1 and replaced it by 2, and a read that comes after both threads
// have finished still returns 1.
// JAM21 (herd7, CorwPlain.java.litmus) forbids it: a write that follows a read of w in the same thread is
// later than w in the coherence order. Happens-before consistency of JLS 17.4 allows it: the two writes
// race, so neither one hides the other from a later read.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class CorwCell { @JvmField var x = 0 }

class CorwProbeTest {
    private fun outcomes(model: Model): Set<Pair<Int, Int>> {
        val e = explore(model) {
            val c = CorwCell()
            var r = -1
            val t0 = thread { c.x = 1 }
            val t1 = thread { r = c.x; if (r == 1) c.x = 2 }
            t0.join(); t1.join()
            r to c.x
        }
        println(e)
        assertTrue(e.exhausted)
        assertNull(e.failure)
        return e.distinctValues
    }

    @Test fun sc() = assertFalse((1 to 1) in outcomes(Model.SC))
    @Test fun jmm() = println("CoRW plain under JMM: outcome (1, 1) allowed = ${(1 to 1) in outcomes(Model.JMM)}")
}
