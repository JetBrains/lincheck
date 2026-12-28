// Apache Ratis 3.3.1 — LifeCycle: a state machine on one AtomicReference<State>.
// transitionIfValid / compareAndTransition (updateAndGet / getAndUpdate), transition(UnaryOperator) (a get + CAS
// retry loop) and checkStateAndClose(closeMethod) (CAS NEW -> CLOSED, or a loop of get + CAS c -> CLOSING, then the
// close method, then CLOSED). Only valid transitions are requested, so no operation throws.
// checkStateAndClose exposes CLOSING while its close method runs, by design, so every observed CLOSING or CLOSED is
// reported as one value; the contract checked is "the given close method will only be executed at most once".
import org.apache.ratis.util.LifeCycle
import org.apache.ratis.util.LifeCycle.State
import org.apache.ratis.util.function.CheckedRunnable
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.UnaryOperator

/** Records whether checkStateAndClose ran it. */
class CloseFlag : CheckedRunnable<RuntimeException> {
    var ran = false
    override fun run() { ran = true }
}

/** NEW -> STARTING -> RUNNING -> PAUSING -> PAUSED -> STARTING; other states are left unchanged. */
class Advance : UnaryOperator<State> {
    override fun apply(s: State): State =
        if (s == State.NEW) State.STARTING
        else if (s == State.STARTING) State.RUNNING
        else if (s == State.RUNNING) State.PAUSING
        else if (s == State.PAUSING) State.PAUSED
        else if (s == State.PAUSED) State.STARTING
        else s
}

@Param(name = "s", gen = IntGen::class, conf = "0:3")
class LifeCycleTest {
    private val lc = LifeCycle("lc")

    private fun target(i: Int): State = when (i) {
        0 -> State.STARTING
        1 -> State.RUNNING
        2 -> State.PAUSING
        else -> State.PAUSED
    }

    private fun show(s: State?): String =
        if (s == null) "unchanged"
        else if (s == State.CLOSING || s == State.CLOSED) "CLOSING|CLOSED"
        else s.name

    @Operation
    fun transitionIfValid(@Param(name = "s") i: Int): Boolean = lc.transitionIfValid(target(i))

    // Valid pairs only: validate() runs only when the current state equals `from`.
    @Operation
    fun compareAndTransition(@Param(name = "s") i: Int): Boolean = when (i) {
        0 -> lc.compareAndTransition(State.NEW, State.STARTING)
        1 -> lc.compareAndTransition(State.STARTING, State.RUNNING)
        2 -> lc.compareAndTransition(State.RUNNING, State.PAUSING)
        else -> lc.compareAndTransition(State.PAUSED, State.STARTING)
    }

    @Operation
    fun advance(): String = show(lc.transition(Advance()))

    @Operation
    fun closeOnce(): String {
        val flag = CloseFlag()
        lc.checkStateAndClose(flag)
        return if (flag.ran) "ran" else "noop"
    }

    @Operation
    fun state(): String = show(lc.currentState)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
            // Two closers of a RUNNING machine, one of them racing with a transition that its CAS must observe.
            addCustomScenario {
                initial { actor(LifeCycleTest::transitionIfValid, 0); actor(LifeCycleTest::transitionIfValid, 1) }
                parallel {
                    thread { actor(LifeCycleTest::closeOnce); actor(LifeCycleTest::advance) }
                    thread { actor(LifeCycleTest::advance); actor(LifeCycleTest::closeOnce); actor(LifeCycleTest::state) }
                }
                post { actor(LifeCycleTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialises State (its PREDECESSORS map), States, the logger and the update lambdas outside the checker.
        init {
            val warm = LifeCycle("warm")
            check(warm.transitionIfValid(State.STARTING) && warm.compareAndTransition(State.STARTING, State.RUNNING))
            check(warm.transition(Advance()) == State.PAUSING && warm.currentState.isPausingOrPaused)
            val flag = CloseFlag()
            warm.checkStateAndClose(flag)
            check(flag.ran && warm.currentState == State.CLOSED && warm.currentState.isClosingOrClosed)
            check(LifeCycle("warm2").checkStateAndClose(CloseFlag()) == State.CLOSED)
        }
    }
}
