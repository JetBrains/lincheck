// Apache Kafka 4.4.0 (kafka-clients) — a KafkaConsumer.wakeup() that arrives when a timed wait of the
// application thread has just expired raises no WakeupException at all (candidate F3 of RESULT.md).
//
// The same scenario as WakeupTriggerLostWakeupTest with one addition for the classic checker, which switches
// threads only at shared-memory accesses of instrumented code and has no switch point at
// AtomicReference.getAndUpdate: the volatile write `timedOut = true` marks the place where the real application
// thread leaves CompletableFuture.get(timeout) with a TimeoutException (JDK 17 CompletableFuture.java:1960,
// ConsumerUtils.java:230-231) before it reaches `finally { wakeupTrigger.clearTask(); }`
// (AsyncKafkaConsumer.java:1819-1823). The marker does not touch the WakeupTrigger or the future.
import org.apache.kafka.clients.consumer.internals.WakeupTrigger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class FindingWakeupLostAtTimeoutTest {
    companion object {
        init {
            // Load and initialize every class the operations use before the checker starts.
            val trigger = WakeupTrigger()
            val first = CompletableFuture<String>()
            trigger.setActiveTask(first)
            check(!first.isDone)
            trigger.clearTask()
            trigger.wakeup()
            val second = CompletableFuture<String>()
            trigger.setActiveTask(second)
            check(second.isDone)
            trigger.clearTask()
            val third = CompletableFuture<String>()
            trigger.setActiveTask(third)
            trigger.wakeup()
            check(third.isDone)
            trigger.clearTask()
        }
    }

    private val trigger = WakeupTrigger()

    /** Whether any blocking call of the application thread has ended with a WakeupException so far. */
    @Volatile
    private var wakeupExceptionRaised = false

    /** Set when a blocking call ends with a TimeoutException; never read by the operations. */
    @Volatile
    private var timedOut = false

    /** One blocking consumer call whose wait runs into its timeout; see WakeupTriggerLostWakeupTest. */
    private fun blockingCallThatTimesOut() {
        val future = CompletableFuture<String>()
        trigger.setActiveTask(future)
        if (future.isDone) wakeupExceptionRaised = true else timedOut = true
        trigger.clearTask()
    }

    @Operation(nonParallelGroup = "application")
    fun timedOutCall() {
        blockingCallThatTimesOut()
    }

    /** The next blocking call of the application thread; tells whether a WakeupException has been raised by now. */
    @Operation(nonParallelGroup = "application")
    fun nextCallAndWakeupExceptionRaised(): Boolean {
        blockingCallThatTimesOut()
        return wakeupExceptionRaised
    }

    /** KafkaConsumer.wakeup(), callable from any thread. */
    @Operation
    fun wakeup() {
        trigger.wakeup()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingWakeupLostAtTimeoutTest::timedOutCall) }
                    thread { actor(FindingWakeupLostAtTimeoutTest::wakeup) }
                }
                post { actor(FindingWakeupLostAtTimeoutTest::nextCallAndWakeupExceptionRaised) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
