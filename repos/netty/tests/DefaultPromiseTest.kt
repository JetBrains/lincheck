// Netty 4.2.21.Final — io.netty.util.concurrent.DefaultPromise: completion races and listener notification.
// Contract (Promise/Future Javadoc): trySuccess "Marks this future as a success and notifies all listeners.
// @return true if and only if successfully marked this future as a success. Otherwise false because this future
// is already marked as either a success or a failure"; cancel "@return ... true if this task is now cancelled";
// addListener "The specified listener is notified when this future is done. If this future is already completed,
// the specified listener is notified immediately."
// The result is one volatile field updated by CAS; the listeners and the notifyingListeners flag are guarded by
// synchronized(this). Listeners run through an executor that executes inline in the calling thread
// (InlineEventExecutor), so that all notifications have happened once every operation has returned.
// notified() is only meaningful at quiescence, therefore the scenarios are hand-written and read it in the
// post part; await/sync/get block and are left out.
import io.netty.util.concurrent.DefaultPromise
import io.netty.util.concurrent.Future
import io.netty.util.concurrent.GenericFutureListener
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DefaultPromiseTest {
    companion object {
        init { NettyWarmUp.touch() }
        private val FAILURE = IllegalStateException("failed")
    }

    private val promise = DefaultPromise<Int>(InlineEventExecutor())
    private val notifications = AtomicInteger()

    @Operation fun trySuccess(v: Int): Boolean = promise.trySuccess(v)
    @Operation fun tryFailure(): Boolean = promise.tryFailure(FAILURE)
    @Operation fun cancel(): Boolean = promise.cancel(false)
    @Operation fun setUncancellable(): Boolean = promise.setUncancellable()
    @Operation fun isDone(): Boolean = promise.isDone
    @Operation fun getNow(): Int? = promise.getNow()

    /** Adds a listener that counts its notifications in the decimal digit number [digit]. */
    @Operation fun addListener(digit: Int) {
        var weight = 1
        repeat(digit) { weight *= 10 }
        val w = weight
        promise.addListener(GenericFutureListener<Future<Int>> { notifications.addAndGet(w) })
    }

    @Operation fun state(): String =
        "done=${promise.isDone} success=${promise.isSuccess} cancelled=${promise.isCancelled} " +
            "now=${promise.getNow()} failed=${promise.cause() === FAILURE}"

    /** One decimal digit per listener: how many times it was notified. */
    @Operation fun notified(): Int = notifications.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
        }
    }
        // Success races with cancellation; both threads then add a listener to the completed promise.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(DefaultPromiseTest::trySuccess, 1); actor(DefaultPromiseTest::addListener, 0) }
                        thread { actor(DefaultPromiseTest::cancel); actor(DefaultPromiseTest::addListener, 1) }
                    }
                    post { actor(DefaultPromiseTest::state); actor(DefaultPromiseTest::notified) }
                }
            }
        }
        // Completion races with addListener while a listener is already registered.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(DefaultPromiseTest::addListener, 0) }
                    parallel {
                        thread { actor(DefaultPromiseTest::trySuccess, 1); actor(DefaultPromiseTest::getNow) }
                        thread { actor(DefaultPromiseTest::addListener, 1); actor(DefaultPromiseTest::isDone) }
                    }
                    post { actor(DefaultPromiseTest::state); actor(DefaultPromiseTest::notified) }
                }
            }
        }
        // setUncancellable + success against cancel, with two registered listeners and a late one.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(DefaultPromiseTest::addListener, 0); actor(DefaultPromiseTest::addListener, 1) }
                    parallel {
                        thread { actor(DefaultPromiseTest::setUncancellable); actor(DefaultPromiseTest::trySuccess, 2) }
                        thread { actor(DefaultPromiseTest::cancel); actor(DefaultPromiseTest::addListener, 2) }
                    }
                    post { actor(DefaultPromiseTest::state); actor(DefaultPromiseTest::notified) }
                }
            }
        }
        // Failure races with success; each thread then observes the outcome.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(DefaultPromiseTest::addListener, 0) }
                    parallel {
                        thread { actor(DefaultPromiseTest::tryFailure); actor(DefaultPromiseTest::isDone) }
                        thread { actor(DefaultPromiseTest::trySuccess, 3); actor(DefaultPromiseTest::getNow) }
                    }
                    post { actor(DefaultPromiseTest::state); actor(DefaultPromiseTest::notified) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
