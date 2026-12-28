// DBeaver @aec07813 — org.jkiss.dbeaver.model.ai.utils.IterablePublisher, the same checks as IterablePublisherTest
// with a cheaper subscriber (plain int fields instead of a StringBuilder) and fewer executions, because
// IterablePublisherTest timed out under the experimental checker (sc and jmm).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.jkiss.dbeaver.model.ai.utils.IterablePublisher
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.Flow
import java.util.concurrent.atomic.AtomicLong

/** Items are recorded as decimal digits of `seq` (1, 12, 123); `active` flags overlapping signals (rule 1.3). */
class IntRecorder : Flow.Subscriber<Int> {
    lateinit var subscription: Flow.Subscription
    private var seq = 0
    private var count = 0
    private var active = false
    private var overlap = false
    private var completed = 0
    private var errors = 0

    override fun onSubscribe(s: Flow.Subscription) {
        subscription = s
    }

    override fun onNext(item: Int) {
        if (active) overlap = true
        active = true
        seq = seq * 10 + item
        count++
        active = false
    }

    override fun onError(t: Throwable) {
        if (active) overlap = true
        errors++
    }

    override fun onComplete() {
        if (active) overlap = true
        active = true
        completed++
        active = false
    }

    /** Rules 1.1, 1.3 and completion: count = min(requested, 3), items 1, 2, 3 in order, one onComplete iff all sent. */
    fun verify(requested: Long) {
        val expected = if (requested < 3) requested.toInt() else 3
        val expectedSeq = if (expected == 0) 0 else if (expected == 1) 1 else if (expected == 2) 12 else 123
        val ok = !overlap && errors == 0 && count == expected && seq == expectedSeq &&
            completed == (if (expected == 3) 1 else 0)
        if (!ok) throw IllegalStateException(
            "seq=$seq count=$count completed=$completed errors=$errors overlap=$overlap requested=$requested"
        )
    }
}

class IterablePublisherSmallTest {
    private val recorder = IntRecorder()
    private val requested = AtomicLong()

    init {
        val source = ArrayList<Int>()
        source.add(1); source.add(2); source.add(3)
        IterablePublisher<Int>(source, Executor { it.run() }).subscribe(recorder)
    }

    @Operation fun request1() {
        requested.addAndGet(1); recorder.subscription.request(1)
    }

    @Operation fun request2() {
        requested.addAndGet(2); recorder.subscription.request(2)
    }

    @Validate fun signals() = recorder.verify(requested.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(IterablePublisherSmallTest::request1); actor(IterablePublisherSmallTest::request1) }
                    thread { actor(IterablePublisherSmallTest::request2) }
                }
                post { actor(IterablePublisherSmallTest::request1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
