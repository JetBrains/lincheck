// floci-io/floci @ 03a5a48 — io.floci.aws.services.cloudformation.WaitConditionSignals: a wait registers its handle
// for a cancellation in a set it took from the map *before* adding to it (computeIfAbsent(...).add, line 250), while
// another wait that ends removes that set from the map once it is empty (computeIfPresent, lines 266-269). The handle
// then sits in a set the map no longer holds, so cancel() of the stack does not find it (lines 349-357) and the wait,
// which already checked the cancellation flag, sleeps until its timeout (line 286; up to 12 hours).
import io.floci.aws.services.cloudformation.WaitConditionSignals
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.time.Duration

/** Thrown by [ReachabilityProbe] to end a wait at the moment it would start holding its thread. */
class ProbeResult(val reachable: Boolean) : RuntimeException(null, null, false, false)

/**
 * The listener WaitConditionSignals tells when a wait starts holding its thread (`awaitHoldingTheThread`, line 278):
 * at that point the wait has registered itself and checked the cancellations (lines 249-259), and it is about to
 * sleep until a signal, a cancel or its timeout. The probe answers whether a `cancel(parent)` issued now would wake
 * it, i.e. whether the wait's handle is in the set `cancel` reads from the map (lines 349-357), then ends the wait.
 */
class ReachabilityProbe(private val waitingByStack: Map<String, Set<Any>>) : WaitConditionSignals.WaitListener {
    override fun waitStarted() {
        // Only the nested stack's wait registers under "nested", so that set holds exactly its handle.
        val mine = waitingByStack["nested"]!!.iterator().next()
        val parentSet = waitingByStack["parent"]
        throw ProbeResult(parentSet != null && parentSet.contains(mine))
    }

    override fun waitEnded() {}
}

class FindingWaitCancelLostTest {
    private val signals = WaitConditionSignals()

    // The private map of the waits per stack (WaitConditionSignals.java:68), read once; the probe only reads it.
    @Suppress("UNCHECKED_CAST")
    private val waitingByStack = WaitConditionSignals::class.java.getDeclaredField("waitingByStack")
        .apply { isAccessible = true }.get(signals) as Map<String, Set<Any>>

    init {
        // A nested stack runs inside its parent: a cancel of the parent must end the nested stack's waits too.
        signals.nestedStackStarted("nested", "parent")
        signals.setWaitListener(ReachabilityProbe(waitingByStack))
    }

    /** A wait condition of the parent stack whose timeout has already passed: it registers, finds nothing, leaves. */
    @Operation
    fun parentWait(): String = signals.await("parent-token", 1, Duration.ZERO, "parent").result().name

    /**
     * A wait condition of the nested stack with the longest timeout AWS allows (12 hours). Returns whether, when it
     * starts holding its thread, a cancel of the parent stack could still reach it.
     */
    @Operation
    fun nestedWaitReachableFromParent(): Boolean =
        try {
            signals.await("nested-token", 1, Duration.ofHours(12), "nested")
            throw IllegalStateException("the wait ended before it held its thread")
        } catch (probe: ProbeResult) {
            probe.reachable
        }

    // Sequentially parentWait() is always TIMEOUT and the nested wait is always reachable from the parent.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingWaitCancelLostTest::parentWait) }
                    thread { actor(FindingWaitCancelLostTest::nestedWaitReachableFromParent) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Class initialisation (the logger, the records, the stream classes of settled) outside the executions.
            WaitConditionSignals().await("warm-up", 1, Duration.ZERO, "warm-up")
        }
    }
}
