// kotlinx.coroutines 1.11.0 — kotlinx.coroutines.flow.StateFlowImpl behind MutableStateFlow().
// "All methods of state flow are thread-safe and can be safely invoked from concurrent coroutines without
// external synchronization" (StateFlow.kt:111-112).
// A new value is written under the flow's lock, but collectors are notified outside of it: the updater walks the
// array of collector slots without the lock ("Benign race on element read from array", StateFlow.kt:350-355),
// while a subscribing collector stores a new slot into that array under the lock (AbstractSharedFlow.kt:41-58).
// The slot is published through a plain array element; its state lives behind a final field (StateFlow.kt:264).
//
// The collectors below run without a dispatcher: on the thread that starts them or resumes them.
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

/** The first collector subscribes while another thread sets a new value: it must end up with that value. */
private fun stateFlowSubscribeVsUpdate(): () -> String = {
    val flow = MutableStateFlow(0)
    val last = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val failures = AtomicInteger(0)
    val subscriber = kotlin.concurrent.thread {
        val body: suspend () -> Unit = { flow.collect { v -> last.set(v) } }
        try {
            huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine))
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val updater = kotlin.concurrent.thread {
        try {
            flow.value = 1
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    subscriber.join()
    updater.join()
    val outcome = "last=${last.get()} value=${flow.value} coroutine=${coroutine.get()} failures=${failures.get()}"
    if (outcome != "last=1 value=1 coroutine=0 failures=0") {
        throw IllegalStateException("the collector missed the update: $outcome")
    }
    outcome
}

/**
 * A second collector subscribes — a new slot goes into the existing slot array — while another thread sets a new
 * value and walks that array without the lock. Both collectors must end up with the new value.
 */
private fun stateFlowSecondSubscriberVsUpdate(): () -> String = {
    val flow = MutableStateFlow(0)
    val last1 = AtomicInteger(-1)
    val last2 = AtomicInteger(-1)
    val coroutine1 = AtomicInteger(0)
    val coroutine2 = AtomicInteger(0)
    val failures = AtomicInteger(0)
    val first: suspend () -> Unit = { flow.collect { v -> last1.set(v) } }
    huntStart(first, HuntCompletion(EmptyCoroutineContext, coroutine1)) // this thread: subscribed and suspended
    val subscriber = kotlin.concurrent.thread {
        val second: suspend () -> Unit = { flow.collect { v -> last2.set(v) } }
        try {
            huntStart(second, HuntCompletion(EmptyCoroutineContext, coroutine2))
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val updater = kotlin.concurrent.thread {
        try {
            flow.value = 1
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    subscriber.join()
    updater.join()
    val outcome = "last1=${last1.get()} last2=${last2.get()} value=${flow.value} " +
        "coroutines=${coroutine1.get()}${coroutine2.get()} failures=${failures.get()}"
    if (outcome != "last1=1 last2=1 value=1 coroutines=00 failures=0") {
        throw IllegalStateException("a collector missed the update: $outcome")
    }
    outcome
}

/**
 * Two threads set different values while a collector is subscribed; the updates are combined by the sequence
 * counter of StateFlowImpl.updateState (StateFlow.kt:326-369). Afterwards the collector must hold the final value.
 */
private fun stateFlowTwoUpdaters(): () -> String = {
    val flow = MutableStateFlow(0)
    val last = AtomicInteger(-1)
    val coroutine = AtomicInteger(0)
    val failures = AtomicInteger(0)
    val body: suspend () -> Unit = { flow.collect { v -> last.set(v) } }
    huntStart(body, HuntCompletion(EmptyCoroutineContext, coroutine)) // this thread: subscribed and suspended
    val updater1 = kotlin.concurrent.thread {
        try {
            flow.value = 1
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    val updater2 = kotlin.concurrent.thread {
        try {
            flow.value = 2
        } catch (e: Exception) {
            failures.incrementAndGet()
        }
    }
    updater1.join()
    updater2.join()
    val value = flow.value
    val outcome = "last=${last.get()} value=$value coroutine=${coroutine.get()} failures=${failures.get()}"
    if (last.get() != value || value == 0 || coroutine.get() != 0 || failures.get() != 0) {
        throw IllegalStateException("the collector is behind the flow: $outcome")
    }
    outcome
}

class StateFlowCollectorTest {
    private fun checkAll(model: Model) {
        printCoroutinesJar()
        val parts = HuntParts("StateFlowCollectorTest.$model")
        parts.part("litmus: second subscriber vs update") {
            huntLitmus("StateFlow second subscriber vs update", model, 6_000, stateFlowSecondSubscriberVsUpdate())
        }
        parts.part("litmus: first subscriber vs update") {
            huntLitmus("StateFlow first subscriber vs update", model, 6_000, stateFlowSubscribeVsUpdate())
        }
        parts.part("litmus: two updaters, one collector") {
            huntLitmus("StateFlow two updaters", model, 6_000, stateFlowTwoUpdaters())
        }
        parts.finish()
    }

    @Test fun sc() = checkAll(Model.SC)

    @Test fun jmm() = checkAll(Model.JMM)

    /** Real threads, no model checker: a sanity check of the litmus blocks. */
    @Test fun classic() {
        printCoroutinesJar()
        huntStress("StateFlow second subscriber vs update", 2_000, stateFlowSecondSubscriberVsUpdate())
        huntStress("StateFlow first subscriber vs update", 2_000, stateFlowSubscribeVsUpdate())
        huntStress("StateFlow two updaters", 2_000, stateFlowTwoUpdaters())
    }
}
