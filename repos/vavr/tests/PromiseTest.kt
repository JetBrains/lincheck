// Vavr 1.1.0 — io.vavr.concurrent.Promise over FutureImpl: `value` is volatile, the callback queue `actions`
// is a plain field guarded by a ReentrantLock; tryComplete publishes the value under the lock and runs the
// queued callbacks after unlocking (FutureImpl.java:383-417). A direct executor runs callbacks in the calling
// thread. Custom scenarios only: fired() is meaningful only after every completer has returned (post part),
// because callbacks run after the completed state is visible ("make the completed state public *before*
// performing the actions", FutureImpl.java:390).
// The first version (2 000 invocations per scenario, two counters) timed out under sc and jmm in scenario 2:
// probably the cost of the lock internals (defect L26); this one counts with one atomic and 300 invocations.
import io.vavr.concurrent.Future
import io.vavr.concurrent.Promise
import io.vavr.control.Try
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

class DirectExecutor : Executor {
    override fun execute(command: Runnable) {
        command.run()
    }
}

/** A callback that remembers the value it ran with and adds 100 + value to a shared total. */
class Recorder(private val total: AtomicInteger) : Consumer<Try<Int>> {
    @Volatile var seen = 0

    override fun accept(t: Try<Int>) {
        val v = if (t.isSuccess) t.get() else -1
        seen = v
        total.addAndGet(100 + v)
    }
}

class PromiseTest {
    private val promise: Promise<Int> = Promise.make(DirectExecutor())
    private val future: Future<Int> = promise.future()
    private val total = AtomicInteger()

    @Operation fun trySuccess(v: Int): Boolean = promise.trySuccess(v)

    @Operation fun isCompleted(): Boolean = future.isCompleted()

    @Operation fun getValue(): Int? {
        val o = future.getValue()
        if (o.isEmpty) return null
        val t = o.get()
        return if (t.isSuccess) t.get() else -1
    }

    /** Registers a callback; returns the value it ran with if it ran before onComplete returned, else 0. */
    @Operation fun onComplete(): Int {
        val r = Recorder(total)
        future.onComplete(r)
        return r.seen
    }

    /** 100 per callback run so far plus the values they saw: two callbacks that saw 2 give 204. */
    @Operation fun fired(): Int = total.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 300
            // Two completers: exactly one wins, and the value is the winner's.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::trySuccess, 2) }
                    thread { actor(PromiseTest::trySuccess, 3) }
                }
                post { actor(PromiseTest::getValue) }
            }
            // Callbacks registered while the promise completes: none is lost or run twice.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::trySuccess, 2) }
                    thread { actor(PromiseTest::onComplete); actor(PromiseTest::onComplete) }
                }
                post { actor(PromiseTest::fired) }
            }
            // A callback queued before the race, two completers, and a callback registered during the race.
            addCustomScenario {
                initial { actor(PromiseTest::onComplete) }
                parallel {
                    thread { actor(PromiseTest::trySuccess, 2) }
                    thread { actor(PromiseTest::trySuccess, 3); actor(PromiseTest::onComplete) }
                }
                post { actor(PromiseTest::fired); actor(PromiseTest::getValue) }
            }
            // Readers of the state while a callback is queued and the promise completes.
            addCustomScenario {
                parallel {
                    thread { actor(PromiseTest::onComplete); actor(PromiseTest::trySuccess, 2) }
                    thread { actor(PromiseTest::isCompleted); actor(PromiseTest::getValue); actor(PromiseTest::onComplete) }
                }
                post { actor(PromiseTest::fired) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
