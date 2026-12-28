// RxJava 3.1.12 — BehaviorSubject: an observer that subscribes while the (single) emitter thread emits
// must receive the current value followed by every later value, without gaps, duplicates or reordering.
// Class Javadoc: "Subject that emits the most recent item it has observed and all subsequent observed items
// to each subscribed Observer"; onNext calls are serialized (one emitter thread), subscribe is thread-safe.
// The value is published with `value.lazySet(o)` under a write lock, the per-observer hand-over between the
// subscribing thread (emitFirst) and the emitting thread (emitNext) uses a monitor, an index and plain flags.
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.subjects.BehaviorSubject
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class BehaviorSubjectLitmusTest {
    private val allowed = setOf(listOf(0, 1, 2), listOf(1, 2), listOf(2))

    private fun run(model: Model): Exploration<List<Int>> = explore(model) {
        val subject = BehaviorSubject.createDefault(0)
        val seen = CopyOnWriteArrayList<Int>()
        val observer = object : Observer<Int> {
            override fun onSubscribe(d: Disposable) {}
            override fun onNext(t: Int) { seen.add(t) }
            override fun onError(e: Throwable) {}
            override fun onComplete() {}
        }
        val emitter = kotlin.concurrent.thread { subject.onNext(1); subject.onNext(2) }
        val subscriber = kotlin.concurrent.thread { subject.subscribe(observer) }
        emitter.join(); subscriber.join()
        seen.toList()
    }

    private fun verify(e: Exploration<List<Int>>) {
        println(e)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "unexpected failure" }
        check(allowed.containsAll(e.distinctValues)) { "unexpected sequences: ${e.distinctValues - allowed}" }
    }

    @Test fun sc() = verify(run(Model.SC))
    @Test fun jmm() = verify(run(Model.JMM))
}
