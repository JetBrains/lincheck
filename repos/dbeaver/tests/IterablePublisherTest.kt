// DBeaver @aec07813 — org.jkiss.dbeaver.model.ai.utils.IterablePublisher: a java.util.concurrent.Flow.Publisher over
// an Iterable, with a lock-free drain loop (AtomicLong requested, AtomicInteger wip) in the style of Reactive Streams
// operators. Two threads request concurrently; the executor is direct, so the drain runs in a requesting thread.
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

/** Records the signals; flags a signal that starts while another one is running (Reactive Streams rule 1.3). */
class Recorder : Flow.Subscriber<Int> {
    lateinit var subscription: Flow.Subscription
    private val items = StringBuilder()
    private var count = 0
    private var inSignal = false
    private var overlap = false
    private var completed = 0
    private var error: String? = null

    override fun onSubscribe(s: Flow.Subscription) {
        subscription = s
    }

    override fun onNext(item: Int) {
        enter(); items.append(item); count++; exit()
    }

    override fun onError(t: Throwable) {
        enter(); error = t.toString(); exit()
    }

    override fun onComplete() {
        enter(); completed++; exit()
    }

    private fun enter() {
        if (inSignal) overlap = true
        inSignal = true
    }

    private fun exit() {
        inSignal = false
    }

    /** Rules 1.1, 1.3 and completion: count = min(requested, 3), items in order, one onComplete iff all 3 sent. */
    fun verify(requested: Long) {
        val expected = minOf(requested, 3L).toInt()
        val state = "items=$items count=$count completed=$completed error=$error overlap=$overlap requested=$requested"
        check(!overlap && error == null) { state }
        check(count == expected && items.toString() == "123".substring(0, expected)) { state }
        check(completed == (if (expected == 3) 1 else 0)) { state }
    }
}

class IterablePublisherTest {
    private val recorder = Recorder()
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
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads request while the other one may be draining.
            addCustomScenario {
                parallel {
                    thread { actor(IterablePublisherTest::request1); actor(IterablePublisherTest::request1) }
                    thread { actor(IterablePublisherTest::request2) }
                }
                post { actor(IterablePublisherTest::request1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
