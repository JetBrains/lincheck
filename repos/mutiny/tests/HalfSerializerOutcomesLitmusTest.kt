// Mutiny 3.3.2 — HalfSerializer: every outcome of onError racing with onComplete, collected over all interleavings.
import hunt.mutiny.*
import io.smallrye.mutiny.helpers.HalfSerializer
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class HalfSerializerOutcomesLitmusTest {
    /** Allowed: the failure wins ("error(test)") or the completion wins ("complete"). */
    @Test fun sc() {
        val e = explore(Model.SC) {
            val downstream = Recorder()
            val wip = AtomicInteger()
            val container = AtomicReference<Throwable>()
            val failing = thread { HalfSerializer.onError(downstream, TestFailure(), wip, container) }
            val completing = thread { HalfSerializer.onComplete(downstream, wip, container) }
            failing.join(); completing.join()
            downstream.log()
        }
        println(e)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty())
        check(e.distinctValues.all { it == "error(test)" || it == "complete" }) { "outcomes: ${e.distinctValues}" }
    }

    companion object {
        init { MutinyWarmUp.ensure() }
    }
}
