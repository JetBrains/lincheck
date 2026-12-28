// Apache Ignite 2.18.0 — org.apache.ignite.internal.util.future.GridFutureAdapter, Ignite's internal future:
// one volatile `state` field updated by CAS holds INIT, a Treiber stack of waiters/listeners (Node.next volatile,
// Node.val final), or the result. listen() pushes a listener or, when the future is done, calls it at once;
// onDone() CASes the result in and then calls every listener of the stack it replaced.
// Listener calls are only checked after the parallel part (calls happen after the state CAS, by design).
import org.apache.ignite.internal.IgniteInternalFuture
import org.apache.ignite.internal.util.future.GridFutureAdapter
import org.apache.ignite.lang.IgniteInClosure
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class FutureAdapterTest {
    private val fut = GridFutureAdapter<Int>()
    private val calls = AtomicInteger()
    private val notDone = AtomicInteger()
    private val resultSum = AtomicInteger()

    /** Registers a listener that counts its calls, whether the future was done, and the result it saw. */
    @Operation fun listen() {
        val c = calls
        val nd = notDone
        val rs = resultSum
        fut.listen(IgniteInClosure<IgniteInternalFuture<Int>> { f ->
            if (!f.isDone) nd.incrementAndGet()
            rs.addAndGet(f.result() ?: 0)
            c.incrementAndGet()
        })
    }

    @Operation fun onDone(v: Int): Boolean = fut.onDone(v)
    @Operation fun isDone(): Boolean = fut.isDone
    @Operation fun result(): Int? = fut.result()
    @Operation fun listeners(): String = "calls=${calls.get()} notDone=${notDone.get()} sum=${resultSum.get()}"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // 1. Two listeners registered while the future completes: each is called once, after completion.
            addCustomScenario {
                parallel {
                    thread { actor(FutureAdapterTest::listen); actor(FutureAdapterTest::listen) }
                    thread { actor(FutureAdapterTest::onDone, 5); actor(FutureAdapterTest::isDone) }
                }
                post { actor(FutureAdapterTest::listeners) }
            }
            // 2. Two completions race (exactly one wins) against a registration and a result() read.
            addCustomScenario {
                initial { actor(FutureAdapterTest::listen) }
                parallel {
                    thread { actor(FutureAdapterTest::onDone, 5); actor(FutureAdapterTest::result) }
                    thread { actor(FutureAdapterTest::listen); actor(FutureAdapterTest::onDone, 6) }
                }
                post { actor(FutureAdapterTest::listeners); actor(FutureAdapterTest::result) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialises GridFutureAdapter (its static INIT node and field updater) outside the model checker.
        init {
            val warm = GridFutureAdapter<Int>()
            val n = AtomicInteger()
            warm.listen(IgniteInClosure<IgniteInternalFuture<Int>> { n.incrementAndGet() })
            check(warm.onDone(1) && !warm.onDone(2) && warm.isDone && warm.result() == 1 && n.get() == 1)
        }
    }
}
