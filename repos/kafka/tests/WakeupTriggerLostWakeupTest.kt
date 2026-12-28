// Apache Kafka 4.4.0 (kafka-clients) — org.apache.kafka.clients.consumer.internals.WakeupTrigger as
// AsyncKafkaConsumer uses it around a *timed* wait, e.g. commitSync(timeout) (AsyncKafkaConsumer.java:1819-1823):
//     wakeupTrigger.setActiveTask(commitFuture);
//     ConsumerUtils.getResult(commitFuture, requestTimer);      // future.get(timeout), ConsumerUtils.java:221-233
//     ... finally { wakeupTrigger.clearTask(); }
//
// Contract, KafkaConsumer.wakeup() (KafkaConsumer.java:1917-1919): "The thread which is blocking in an operation
// will throw WakeupException. If no thread is blocking in a method which can throw WakeupException, the next call
// to such a method will raise it instead."
//
// Suspicion: WakeupTrigger.wakeup() forgets the wakeup once it has completed the active future
// (WakeupTrigger.java:46-51), but a wait that has just timed out never looks at that future again.
import org.apache.kafka.clients.consumer.internals.WakeupTrigger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class WakeupTriggerLostWakeupTest {
    companion object {
        init {
            // Load and initialize every class the operations use before the checker starts,
            // and check the sequential behaviour on the way.
            val trigger = WakeupTrigger()
            val first = CompletableFuture<String>()
            trigger.setActiveTask(first)
            check(!first.isDone)                          // nobody woke the call up: it times out
            trigger.clearTask()
            trigger.wakeup()                              // nothing is blocking: remembered for the next call
            val second = CompletableFuture<String>()
            trigger.setActiveTask(second)
            check(second.isDone)                          // the next call is woken up
            trigger.clearTask()
            val third = CompletableFuture<String>()
            trigger.setActiveTask(third)
            trigger.wakeup()                              // a call is blocking: it is woken up
            check(third.isDone)
            trigger.clearTask()
        }
    }

    private val trigger = WakeupTrigger()

    /** Whether any blocking call of the application thread has ended with a WakeupException so far. */
    @Volatile
    private var wakeupExceptionRaised = false

    /**
     * One blocking consumer call whose wait runs into its timeout. CompletableFuture.get(timeout) takes a last
     * look at the future when the time is up (JDK 17 CompletableFuture.timedGet, CompletableFuture.java:1926):
     * a future completed by wakeup() makes the call end with WakeupException, a pending one with TimeoutException
     * (CompletableFuture.java:1960, ConsumerUtils.java:230-231). Either way `finally` clears the task.
     */
    private fun blockingCallThatTimesOut() {
        val future = CompletableFuture<String>()
        trigger.setActiveTask(future)
        if (future.isDone) wakeupExceptionRaised = true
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

    // One wakeup() while a blocking call runs into its timeout, then one more blocking call:
    // sequentially one of the two calls always ends with a WakeupException.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(WakeupTriggerLostWakeupTest::timedOutCall) }
                    thread { actor(WakeupTriggerLostWakeupTest::wakeup) }
                }
                post { actor(WakeupTriggerLostWakeupTest::nextCallAndWakeupExceptionRaised) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
