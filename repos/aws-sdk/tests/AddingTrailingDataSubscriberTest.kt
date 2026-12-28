// aws-sdk-java-v2 utils 2.60.1 — AddingTrailingDataSubscriber: the upstream completes while the downstream requests.
// Class Javadoc: "Allows to send trailing data before invoking onComplete on the downstream subscriber."
// request() adds demand and then reads the volatile `onCompleteCalledByUpstream`; onComplete() sets that flag and then
// reads the demand inside the synchronized sendTrailingDataAndCompleteIfNeeded (AddingTrailingDataSubscriber.java:
// 84-96, 119-122, 137-166). The trailing data are 7 and 8. The upstream sends only what was requested (rule 1.01);
// the upstream signals and the downstream requests each form a serial group (rules 1.03, 2.7).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import software.amazon.awssdk.utils.async.AddingTrailingDataSubscriber
import java.util.function.Supplier

/**
 * The trailing data 7, 8, in a java.util.ArrayList built here. With Kotlin's `listOf(7, 8)` (first a lambda, then
 * this named class) the experimental checker failed to replay the allocation in `Arrays$ArrayList.iterator()` and
 * hung, under sc and jmm (out/logs/first-version/, out/logs/second-version/).
 */
class TrailingData : Supplier<Iterable<Int>> {
    override fun get(): Iterable<Int> {
        val data = java.util.ArrayList<Int>(2)
        data.add(7)
        data.add(8)
        return data
    }
}

class AddingTrailingDataSubscriberTest {
    private val downstream = Recorder(initialRequest = 0)
    private val subscriber = AddingTrailingDataSubscriber<Int>(downstream, TrailingData())

    init {
        subscriber.onSubscribe(UpstreamSubscription())
    }

    @Operation(nonParallelGroup = "upstream") fun upstreamNext(v: Int) = subscriber.onNext(v)
    @Operation(nonParallelGroup = "upstream") fun upstreamComplete() = subscriber.onComplete()
    @Operation(nonParallelGroup = "downstream") fun request(n: Long) = downstream.request(n)

    /** What the downstream subscriber has received. */
    @Operation fun received(): String = downstream.log()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            // Completion against a request of 2: both trailing items, then onComplete, exactly once.
            addCustomScenario {
                initial {
                    actor(AddingTrailingDataSubscriberTest::request, 1L)
                    actor(AddingTrailingDataSubscriberTest::upstreamNext, 5)
                }
                parallel {
                    thread { actor(AddingTrailingDataSubscriberTest::upstreamComplete) }
                    thread { actor(AddingTrailingDataSubscriberTest::request, 2L) }
                }
                post { actor(AddingTrailingDataSubscriberTest::received) }
            }
            // The upstream uses one unit of demand and completes while one more unit is requested: 7 is sent, 8 waits.
            addCustomScenario {
                initial { actor(AddingTrailingDataSubscriberTest::request, 1L) }
                parallel {
                    thread {
                        actor(AddingTrailingDataSubscriberTest::upstreamNext, 5)
                        actor(AddingTrailingDataSubscriberTest::upstreamComplete)
                    }
                    thread { actor(AddingTrailingDataSubscriberTest::request, 1L) }
                }
                post { actor(AddingTrailingDataSubscriberTest::received) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { AwsWarmUp.ensure() }
    }
}
