// Apache Cassandra 5.0.9 — org.apache.cassandra.utils.concurrent.AsyncPromise (AsyncFuture / AbstractFuture /
// ListenerList / IntrusiveStack): completion racing with listener registration.
// The listener stack links its nodes through a plain field (IntrusiveStack.next) and is handed over by CAS.
import org.apache.cassandra.utils.concurrent.AsyncPromise
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Contract (AbstractFuture.addListener): "Add a listener to be invoked once this future completes ...
 * if notifyExecutor is unset, they are invoked in the order they are added."
 * A listener may be run by another thread that is already notifying, so notified() is read only in the post part,
 * when every operation has returned: each registered listener must then have run exactly once, in registration order.
 */
class AsyncPromiseListenersTest {
    private val promise = AsyncPromise<Int>()
    private val notified = ConcurrentLinkedQueue<Int>()

    @Operation fun trySuccess(v: Int): Boolean = promise.trySuccess(v)
    @Operation fun cancel(): Boolean = promise.cancel(false)
    @Operation fun setUncancellable(): Boolean = promise.setUncancellable()
    @Operation fun addListener(id: Int) { promise.addListener(Runnable { notified.add(id) }) }
    @Operation fun state(): String = "${promise.isDone},${promise.isCancelled},${promise.getNow()}"
    @Operation fun notified(): List<Int> = notified.toList()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {   // registration racing with completion
                parallel {
                    thread { actor(AsyncPromiseListenersTest::addListener, 1); actor(AsyncPromiseListenersTest::addListener, 2) }
                    thread { actor(AsyncPromiseListenersTest::trySuccess, 7) }
                }
                post { actor(AsyncPromiseListenersTest::notified); actor(AsyncPromiseListenersTest::state) }
            }
            addCustomScenario {   // a listener registered before, others while the completing thread is notifying
                initial { actor(AsyncPromiseListenersTest::addListener, 1) }
                parallel {
                    thread { actor(AsyncPromiseListenersTest::trySuccess, 7); actor(AsyncPromiseListenersTest::addListener, 2) }
                    thread { actor(AsyncPromiseListenersTest::addListener, 3); actor(AsyncPromiseListenersTest::addListener, 4) }
                }
                post { actor(AsyncPromiseListenersTest::notified); actor(AsyncPromiseListenersTest::state) }
            }
            addCustomScenario {   // two completions and a cancellation compete; listeners on both sides
                initial { actor(AsyncPromiseListenersTest::addListener, 1) }
                parallel {
                    thread { actor(AsyncPromiseListenersTest::trySuccess, 7); actor(AsyncPromiseListenersTest::state) }
                    thread { actor(AsyncPromiseListenersTest::cancel); actor(AsyncPromiseListenersTest::addListener, 2) }
                }
                post { actor(AsyncPromiseListenersTest::notified); actor(AsyncPromiseListenersTest::state) }
            }
            addCustomScenario {   // setUncancellable against cancel and success
                parallel {
                    thread { actor(AsyncPromiseListenersTest::setUncancellable); actor(AsyncPromiseListenersTest::trySuccess, 7) }
                    thread { actor(AsyncPromiseListenersTest::cancel); actor(AsyncPromiseListenersTest::state) }
                }
                post { actor(AsyncPromiseListenersTest::state) }
            }
            addCustomScenario {   // three threads: two registering, one completing
                parallel {
                    thread { actor(AsyncPromiseListenersTest::addListener, 1) }
                    thread { actor(AsyncPromiseListenersTest::addListener, 2) }
                    thread { actor(AsyncPromiseListenersTest::trySuccess, 7) }
                }
                post { actor(AsyncPromiseListenersTest::notified) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
