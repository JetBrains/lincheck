// OrientDB 3.2.58 — ScalableRWLock as litmus programs (see LockLitmus.kt).
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ScalableRWLockLitmusTest {
    @Test fun classic() = classicLock(spin = false)
    @Test fun sc() = exploreLock(Model.SC, spin = false)
    @Test fun jmm() = exploreLock(Model.JMM, spin = false)
}
