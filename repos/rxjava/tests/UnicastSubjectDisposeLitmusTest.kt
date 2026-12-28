// RxJava 3.1.12 — UnicastSubject: subscribe() racing with the dispose() of the Disposable handed to the
// observer in onSubscribe. subscribeActual publishes the observer with `downstream.lazySet(observer)` and
// only then reads the volatile `disposed` flag; dispose() sets `disposed` and clears `downstream` with lazySet.
// Contract (Subject Javadoc): "All methods except the onSubscribe, onNext, onError and onComplete are
// thread-safe"; hasObservers(): "Returns true if the subject has any Observers. The method is thread-safe."
// Litmus: after both threads have finished, a disposed single observer must not be reported by hasObservers().
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.subjects.UnicastSubject
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class UnicastSubjectDisposeLitmusTest {
    /**
     * Outcomes: "not-disposed" (the disposer ran before onSubscribe handed out the Disposable),
     * "disposed, hasObservers=false" (expected), "disposed, hasObservers=true" (stale observer).
     */
    private fun run(model: Model): Exploration<String> = explore(model) {
        val subject = UnicastSubject.create<Int>(8)
        val handle = AtomicReference<Disposable>()
        val observer = object : Observer<Int> {
            override fun onSubscribe(d: Disposable) { handle.set(d) }
            override fun onNext(t: Int) {}
            override fun onError(e: Throwable) {}
            override fun onComplete() {}
        }
        var disposed = false
        val subscriber = kotlin.concurrent.thread { subject.subscribe(observer) }
        val disposer = kotlin.concurrent.thread {
            val d = handle.get()
            if (d != null) { d.dispose(); disposed = true }
        }
        subscriber.join(); disposer.join()
        if (!disposed) "not-disposed" else "disposed, hasObservers=${subject.hasObservers()}"
    }

    @Test fun sc() {
        val e = run(Model.SC)
        println(e)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "unexpected failure" }
        check("disposed, hasObservers=true" !in e.distinctValues) { "stale observer under SC" }
    }

    @Test fun jmm() {
        val e = run(Model.JMM)
        println(e)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "unexpected failure" }
        check("disposed, hasObservers=true" !in e.distinctValues) { "stale observer under JMM: ${e.distinctValues}" }
    }
}
