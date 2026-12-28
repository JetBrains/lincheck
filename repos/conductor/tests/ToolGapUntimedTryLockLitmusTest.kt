// Tool gap G1, smallest form (verifier): two threads each call the untimed ReentrantLock.tryLock() once and never
// unlock. On a real JVM exactly one of them gets true and neither waits: the outcomes are "true false" and
// "false true". Under sc/jmm the integration build's API-level lock model (LockApi.kt, the TRY_LOCK branch of
// ManagedStrategy.processLockApiCall, added by the experimental change) reads the lock state and, if it read "free",
// acquires the lock's monitor; when both threads read "free" first, the second one blocks on the monitor that the
// first never releases, and the exploration reports a hang instead of the outcome "true false".
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

class ToolGapUntimedTryLockLitmusTest {
    @Test fun sc() {
        val e = explore(Model.SC, invocations = 200) {
            val lock = ReentrantLock()
            var first = false
            var second = false
            val t1 = thread { first = lock.tryLock() }
            val t2 = thread { second = lock.tryLock() }
            t1.join()
            t2.join()
            "$first $second"
        }
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "a non-blocking tryLock was reported as blocked: ${e.failure}" }
        check(e.exhausted && e.distinctValues == setOf("true false", "false true")) { "outcomes ${e.distinctValues}" }
    }
}
