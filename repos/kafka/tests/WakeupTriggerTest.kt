// Apache Kafka 4.4.0 (kafka-clients) — org.apache.kafka.clients.consumer.internals.WakeupTrigger,
// the lock-free state machine behind KafkaConsumer.wakeup() of the new consumer (AsyncKafkaConsumer,
// group.protocol=consumer) and of the share consumer (ShareConsumerImpl).
//
// Contract, KafkaConsumer.wakeup() (KafkaConsumer.java:1917-1919): "This method is thread-safe ... The thread
// which is blocking in an operation will throw WakeupException. If no thread is blocking in a method which can
// throw WakeupException, the next call to such a method will raise it instead."
// The consumer itself is single-threaded, so the application-side operation is in a non-parallel group.
//
// Suspicion: the state is one AtomicReference updated with getAndUpdate, whose update functions have side
// effects (WakeupTrigger.java:46 completes the active future with a WakeupException) although
// AtomicReference.getAndUpdate re-applies the function when its compare-and-set fails.
import org.apache.kafka.clients.consumer.internals.WakeupTrigger
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class WakeupTriggerTest {
    companion object {
        init {
            // Load and initialize every class the operations use (CompletableFuture, WakeupException, the
            // lambdas of WakeupTrigger) before the checker starts, and check the sequential behaviour on the way.
            val trigger = WakeupTrigger()
            trigger.wakeup()                              // nothing is blocking: remembered for the next call
            val first = CompletableFuture<String>()
            trigger.setActiveTask(first)
            check(!first.complete("done"))                // the next call is woken up
            trigger.clearTask()
            val second = CompletableFuture<String>()
            trigger.setActiveTask(second)
            trigger.wakeup()                              // a call is blocking: it is woken up
            check(!second.complete("done"))
            trigger.clearTask()
            val third = CompletableFuture<String>()
            trigger.setActiveTask(third)
            check(third.complete("done"))                 // and the wakeup is used up
            trigger.clearTask()
        }
    }

    private val trigger = WakeupTrigger()

    /**
     * One blocking consumer call, as AsyncKafkaConsumer makes it (e.g. commitSync, AsyncKafkaConsumer.java:1819-1823):
     * register the future as the active task, wait for it, clear the task in `finally`.
     * The wait is replaced by its two possible ends: the result arrives (`complete` succeeds),
     * unless wakeup() has completed the future with a WakeupException before.
     *
     * @return whether the call ends with a WakeupException.
     */
    @Operation(nonParallelGroup = "application")
    fun blockingCall(): Boolean {
        val future = CompletableFuture<String>()
        trigger.setActiveTask(future)
        val wokenUp = !future.complete("done")
        trigger.clearTask()
        return wokenUp
    }

    /** KafkaConsumer.wakeup(), callable from any thread. */
    @Operation
    fun wakeup() {
        trigger.wakeup()
    }

    // One wakeup() while the application thread makes two blocking calls in a row:
    // sequentially at most one of the two calls is woken up.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(WakeupTriggerTest::blockingCall); actor(WakeupTriggerTest::blockingCall) }
                    thread { actor(WakeupTriggerTest::wakeup) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
