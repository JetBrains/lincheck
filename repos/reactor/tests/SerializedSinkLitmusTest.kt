// reactor-core 3.8.8 — the guard of the default (thread-safe) sinks, SinksSpecs.AbstractSerializedSink:
// a CAS on `wip` plus `LOCKED_AT.lazySet(this, currentThread)`, which the source justifies in a comment.
// Sinks.one() = SinkOneSerialized over SinkOneMulticast (plain `value` field published by a CAS).
//
// Documented behaviour (Sinks Javadoc): "these sinks are thread safe in the sense that they will detect
// concurrent access and fail fast on one of the attempts" (EmitResult.FAIL_NON_SERIALIZED).
// That is not linearizable by design, so the checks are assertions over the outcomes of litmus programs.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import reactor.core.publisher.Sinks
import kotlin.concurrent.thread

/** Exactly one of two racing emitters wins; the loser failed fast or came after the termination. */
private val ALLOWED = setOf(
    "OK FAIL_TERMINATED FAIL_TERMINATED 1,complete",
    "OK FAIL_NON_SERIALIZED FAIL_TERMINATED 1,complete",
    "FAIL_TERMINATED OK FAIL_TERMINATED 2,complete",
    "FAIL_NON_SERIALIZED OK FAIL_TERMINATED 2,complete",
)

/**
 * Two threads emit a value concurrently. Afterwards a late subscriber must receive the value of the
 * emitter that got OK, and the guard must be free again (a third emission answers FAIL_TERMINATED,
 * not FAIL_NON_SERIALIZED).
 * Outcome: the three emit results and what the late subscriber received.
 */
private fun twoEmitters(): String {
    val sink = Sinks.one<Int>()
    var r1 = ""
    var r2 = ""
    val t1 = thread { r1 = sink.tryEmitValue(1).name }
    val t2 = thread { r2 = sink.tryEmitValue(2).name }
    t1.join()
    t2.join()
    val late = Recorder()
    sink.asMono().subscribe(late)
    val r3 = sink.tryEmitValue(3).name
    return "$r1 $r2 $r3 ${late.log()}"
}

/**
 * As above, with a subscriber that re-enters the sink from `onNext`: the re-entrant call runs on the thread
 * that holds the guard, so it must pass the guard (FAIL_TERMINATED), never fail as FAIL_NON_SERIALIZED.
 * Outcome: the two emit results, the result of the re-entrant emission, and what the subscriber received.
 */
private fun twoEmittersReentrant(): String {
    val sink = Sinks.one<Int>()
    var reentrant = "none"
    val early = Recorder(onNextHook = { reentrant = sink.tryEmitValue(9).name })
    sink.asMono().subscribe(early)
    var r1 = ""
    var r2 = ""
    val t1 = thread { r1 = sink.tryEmitValue(1).name }
    val t2 = thread { r2 = sink.tryEmitValue(2).name }
    t1.join()
    t2.join()
    return "$r1 $r2 $reentrant ${early.log()}"
}

private fun requireAllowed(outcome: String) {
    if (outcome !in ALLOWED) throw IllegalStateException("outcome outside the specification: $outcome")
}

class SerializedSinkLitmusTest {
    private fun exploreAll(model: Model) {
        val programs = listOf<Pair<String, () -> String>>(
            "twoEmitters" to { twoEmitters() },
            "twoEmittersReentrant" to { twoEmittersReentrant() },
        )
        val problems = mutableListOf<String>()
        for ((name, program) in programs) {
            val e = explore(model, invocations = 10_000, block = program)
            println("== $name under $model")
            println(e)
            if (e.failure != null) problems += "$name: checker failure"
            if (e.exceptions.isNotEmpty()) problems += "$name: exceptions ${e.exceptions.map { it.toString() }.toSet()}"
            val unexpected = e.distinctValues - ALLOWED
            if (unexpected.isNotEmpty()) problems += "$name: outcomes outside the specification: $unexpected"
        }
        check(problems.isEmpty()) { problems.joinToString("\n") }
    }

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        Lincheck.runConcurrentTest(10_000) { requireAllowed(twoEmitters()) }
        Lincheck.runConcurrentTest(10_000) { requireAllowed(twoEmittersReentrant()) }
    }

    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        init { ReactorWarmUp.ensure() }
    }
}
