// Tomcat 11.0.29 — org.apache.tomcat.util.threads.LimitLatch with two acquiring threads.
//
// Suspicion (from the source): Sync.tryAcquireShared increments the counter first and takes the increment
// back when the limit is exceeded (LimitLatch.java:46-53). While a failing acquirer sits between the two
// steps the counter is one too high, so another acquirer can fail although a share has been returned -
// after the releasing thread has already found nobody to wake up.
//
// Scenario (limit 1, one share held by the initial part):
//   thread 1: up, down          thread 2: down, up, down
// With a correct latch every interleaving terminates: thread 2 returns the share, one `up` takes it and
// returns it, then the other one takes it. A hang is a lost wake-up.
//
// `up` would block in a sequential run at the limit, so the default specification (the test class itself)
// cannot be used: the specification is a plain counter, and the operations return nothing but the final
// count, which is 0 in every order. The only failure this test can report is a hang.
//
// Status: `sc` and `classic` both ran into the 240 s timeout without a verdict, `jmm` was not run.
// LimitLatchRealThreadsTest replays the suspected interleaving with real threads.
import org.apache.tomcat.util.threads.LimitLatch
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LimitLatchCounterSpec {
    private var count = 0L
    fun up() { count++ }
    fun down() { count-- }
    fun count(): Long = count
}

class LimitLatchTwoAcquirersTest {
    private val latch = LimitLatch(1)

    @Operation fun up() { latch.countUpOrAwait() }
    @Operation fun down() { latch.countDown() }
    @Operation fun count(): Long = latch.count

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100_000
            minimizeFailedScenario = false
            sequentialSpecification = LimitLatchCounterSpec::class.java
            addCustomScenario {
                initial { actor(LimitLatchTwoAcquirersTest::up) }
                parallel {
                    thread {
                        actor(LimitLatchTwoAcquirersTest::up)
                        actor(LimitLatchTwoAcquirersTest::down)
                    }
                    thread {
                        actor(LimitLatchTwoAcquirersTest::down)
                        actor(LimitLatchTwoAcquirersTest::up)
                        actor(LimitLatchTwoAcquirersTest::down)
                    }
                }
                post { actor(LimitLatchTwoAcquirersTest::count) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
