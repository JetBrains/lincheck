// Reduced shape of the classic failure of LocalGridModelTest with the default loop detection
// (out/logs/LocalGridModelTest.classic.log): "The execution has hung" for reserve(1) || reserve(1), where one thread
// holds the write lock of a fair ReentrantReadWriteLock and the other waits for it. The holder's critical section
// scans HashMap tables of 16 buckets several times (HashMap.HashIterator.<init>, HashMap.KeySpliterator.tryAdvance);
// each scan of 10 or more buckets is taken for a spin loop ("switch (reason: active lock detected)"), the switch goes
// to the waiting thread, which runs up to 10 more iterations of AbstractQueuedSynchronizer.acquire's loop
// (AbstractQueuedSynchronizer.java:656) and is switched back; after a few scans the waiter's loop crosses the loop
// bound (50) and the checker reports a hang, although the holder finishes after a bounded number of steps.
// Raising loopIterationsBeforeThreadSwitch to 100 removes the failure in LocalGridModelTest.
// No Selenium code: one element in the last bucket of a 16-bucket HashSet, scanned 8 times under the write lock;
// every update returns 8 * 15 = 120.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantReadWriteLock

class ToolGapLockedHashScanHangTest {
    private val lock = ReentrantReadWriteLock(true)
    private var set = HashSet<Int>().apply { add(15) }

    @Operation fun update(): Int {
        val writeLock = lock.writeLock()
        writeLock.lock()
        try {
            var sum = 0
            for (pass in 1..8) {
                for (x in set) sum += x
            }
            set = HashSet(set)
            return sum
        } finally {
            writeLock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLockedHashScanHangTest::update) }
                    thread { actor(ToolGapLockedHashScanHangTest::update) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
