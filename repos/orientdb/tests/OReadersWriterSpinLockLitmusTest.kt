// OrientDB 3.2.58 — OReadersWriterSpinLock as litmus programs (see LockLitmus.kt).
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class OReadersWriterSpinLockLitmusTest {
    @Test fun classic() = classicLock(spin = true)
    @Test fun sc() = exploreLock(Model.SC, spin = true)
    @Test fun jmm() = exploreLock(Model.JMM, spin = true)
}
