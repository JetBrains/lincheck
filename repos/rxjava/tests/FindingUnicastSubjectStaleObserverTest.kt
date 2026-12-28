// RxJava 3.1.12 — UnicastSubject: hasObservers() stays true (and the observer stays referenced) after the
// only observer has been disposed, when dispose() races with subscribe().
// subscribeActual: `downstream.lazySet(observer); if (disposed) { downstream.lazySet(null); return; } drain();`
// dispose():       `disposed = true; ...; downstream.lazySet(null); if (wip.getAndIncrement() == 0) { downstream.lazySet(null); ... }`
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.subjects.UnicastSubject
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class FindingUnicastSubjectStaleObserverTest {
    private val subject = UnicastSubject.create<Int>(8)

    /** The Disposable the subject hands to its observer in onSubscribe. */
    private val handle = AtomicReference<Disposable>()

    @Operation fun subscribe() = subject.subscribe(object : Observer<Int> {
        override fun onSubscribe(d: Disposable) { handle.set(d) }
        override fun onNext(t: Int) {}
        override fun onError(e: Throwable) {}
        override fun onComplete() {}
    })

    /** Disposes the observer if it has received its Disposable already; returns whether it did. */
    @Operation fun dispose(): Boolean {
        val d = handle.get() ?: return false
        d.dispose()
        return true
    }

    @Operation fun hasObservers(): Boolean = subject.hasObservers()

    // One thread subscribes, another disposes the subscription; afterwards the subject is asked for observers.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingUnicastSubjectStaleObserverTest::subscribe) }
                    thread { actor(FindingUnicastSubjectStaleObserverTest::dispose) }
                }
                post { actor(FindingUnicastSubjectStaleObserverTest::hasObservers) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
