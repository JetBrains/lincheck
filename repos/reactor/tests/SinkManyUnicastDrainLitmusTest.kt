// reactor-core 3.8.8 — Sinks.many().unicast().onBackpressureBuffer(queue) (reactor.core.publisher.SinkManyUnicast):
// the queue-drain protocol of reactor. The emitter offers into an SPSC queue whose slots are written with
// lazySet, then both sides run "increment `wip`, drain if it was 0, re-check `wip` before leaving".
// A lost wakeup would leave a requested element (or the completion) undelivered after both threads are done.
// Delivery is asynchronous by design (whoever holds `wip` delivers), so this is an assertion on the final
// state of litmus programs, not a linearizability test.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks
import reactor.util.concurrent.Queues
import kotlin.concurrent.thread

/** One thread emits an element and completes; the other subscribes and requests one element. */
private fun emitVersusSubscribeAndRequest(): String {
    val sink = Sinks.many().unicast().onBackpressureBuffer<Int>(Queues.unbounded<Int>(8).get())
    val subscriber = Recorder(initialRequest = 0)
    val emitter = thread {
        sink.tryEmitNext(1)
        sink.tryEmitComplete()
    }
    val consumer = thread {
        sink.asFlux().subscribe(subscriber)
        subscriber.request(1)
    }
    emitter.join()
    consumer.join()
    return subscriber.log()
}

/** The subscriber is subscribed without demand; one thread emits two elements, the other requests twice. */
private fun twoEmitsVersusTwoRequests(): String {
    val sink = Sinks.many().unicast().onBackpressureBuffer<Int>(Queues.unbounded<Int>(8).get())
    val subscriber = Recorder(initialRequest = 0)
    sink.asFlux().subscribe(subscriber)
    val emitter = thread {
        sink.tryEmitNext(1)
        sink.tryEmitNext(2)
    }
    val consumer = thread {
        subscriber.request(1)
        subscriber.request(1)
    }
    emitter.join()
    consumer.join()
    return subscriber.log()
}

private fun requireOutcome(expected: String, outcome: String) {
    if (outcome != expected) throw IllegalStateException("expected $expected, got $outcome")
}

class SinkManyUnicastDrainLitmusTest {
    private fun exploreAll(model: Model) {
        val programs = listOf<Triple<String, String, () -> String>>(
            Triple("emitVersusSubscribeAndRequest", "1,complete", { emitVersusSubscribeAndRequest() }),
            Triple("twoEmitsVersusTwoRequests", "1,2,", { twoEmitsVersusTwoRequests() }),
        )
        val problems = mutableListOf<String>()
        for ((name, expected, program) in programs) {
            val e = explore(model, invocations = 10_000, block = program)
            println("== $name under $model, expected outcome: $expected")
            println(e)
            if (e.failure != null) problems += "$name: checker failure"
            if (e.exceptions.isNotEmpty()) problems += "$name: exceptions ${e.exceptions.map { it.toString() }.toSet()}"
            val unexpected = e.distinctValues - expected
            if (unexpected.isNotEmpty()) problems += "$name: outcomes other than $expected: $unexpected"
        }
        check(problems.isEmpty()) { problems.joinToString("\n") }
    }

    /** The mature model checker: the block throws on any other outcome. */
    @Test fun classic() {
        Lincheck.runConcurrentTest(10_000) { requireOutcome("1,complete", emitVersusSubscribeAndRequest()) }
        Lincheck.runConcurrentTest(10_000) { requireOutcome("1,2,", twoEmitsVersusTwoRequests()) }
    }

    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}
