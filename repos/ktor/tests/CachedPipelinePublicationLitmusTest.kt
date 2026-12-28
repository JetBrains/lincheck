// ktor-utils 3.6.1 — io.ktor.util.pipeline.Pipeline, published the way ktor-server-core publishes route pipelines.
//
// io.ktor.server.routing.RoutingNode (ktor-server-core 3.6.1, RoutingNode.kt) builds the pipeline of a route on the
// first request and caches it in a PLAIN field:
//
//     47   private var cachedPipeline: ApplicationCallPipeline? = null
//    104   internal fun buildPipeline(): ApplicationCallPipeline = cachedPipeline ?: run {
//    106       val pipeline = ApplicationCallPipeline(developmentMode, application.environment)
//    115           pipeline.merge(routePipeline)                                   // ancestors first, the route last
//    116           pipeline.receivePipeline.merge(routePipeline.receivePipeline)
//    117           pipeline.sendPipeline.merge(routePipeline.sendPipeline)
//    122           pipeline.intercept(Call) { ... handlers[index].invoke(routingContext) }
//    130       cachedPipeline = pipeline
//
// and RoutingRoot.executeResult (RoutingRoot.kt:110-159) uses the result on every request:
// `second.isEmpty` on the receive and send pipelines, then `routingCallPipeline.execute(call)`.
// Request threads race on `cachedPipeline`; the comment at RoutingNode.kt:94 says "We don't need synchronisation here".
//
// ktor-server-core needs a running Application, so the three programs below keep the publication protocol
// (RouteNodeStandIn mirrors the quoted lines for ONE of the three pipelines) and use the real Pipeline class
// for everything the racing threads do: merge, intercept, isEmpty, execute.
import io.ktor.util.pipeline.Pipeline
import io.ktor.util.pipeline.PipelineInterceptor
import io.ktor.util.pipeline.PipelinePhase
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/** Subject of the test pipelines: every interceptor that runs sets its bit. */
class Tally {
    @JvmField var mask = 0
}

typealias TallyPipeline = Pipeline<Tally, Unit>

fun marker(bit: Int): PipelineInterceptor<Tally, Unit> = { subject -> subject.mask = subject.mask or bit }

/** RoutingNode.kt:47 and 104-131, for one pipeline: merge the ancestors, then the route itself, add the handler, cache. */
class RouteNodeStandIn(
    private val phase: PipelinePhase,
    private val ancestor: TallyPipeline,
    private val own: TallyPipeline,
    private val handler: PipelineInterceptor<Tally, Unit>?,
) {
    private var cachedPipeline: TallyPipeline? = null

    fun buildPipeline(): TallyPipeline = cachedPipeline ?: run {
        val pipeline = TallyPipeline(phase)
        pipeline.merge(ancestor)
        pipeline.merge(own)
        val handler = handler
        if (handler != null) pipeline.intercept(phase, handler)
        cachedPipeline = pipeline
        pipeline
    }
}

object NoCompletion : Continuation<Any?> {
    override val context: CoroutineContext get() = EmptyCoroutineContext
    override fun resumeWith(result: Result<Any?>) {}
}

/** Pipeline.execute without a coroutine library: the interceptors never suspend. Returns the bits of the interceptors that ran. */
fun runPipeline(pipeline: TallyPipeline): Int {
    val tally = Tally()
    val block: suspend () -> Tally = { pipeline.execute(Unit, tally) }
    val result = block.startCoroutineUninterceptedOrReturn(NoCompletion)
    check(result !== COROUTINE_SUSPENDED) { "the pipeline suspended" }
    return tally.mask
}

// Exception codes; the interceptor bits used by the three programs stay below 4.
const val INDEX_OUT_OF_BOUNDS = 4
const val CLASS_CAST = 5
const val NPE = 8
const val OTHER_EXCEPTION = 9

/** [runPipeline], with an exception thrown by the pipeline reported as a value. */
fun runCode(pipeline: TallyPipeline): Int = try {
    runPipeline(pipeline)
} catch (e: NullPointerException) {
    NPE
} catch (e: IndexOutOfBoundsException) {
    INDEX_OUT_OF_BOUNDS
} catch (e: ClassCastException) {
    CLASS_CAST
} catch (e: RuntimeException) {
    OTHER_EXCEPTION
}

/** A sibling route below the same ancestors was requested earlier: the ancestors' interceptor lists are already cached. */
fun primeAsSiblingRoute(phase: PipelinePhase, ancestor: TallyPipeline, own: TallyPipeline) {
    val sibling = TallyPipeline(phase)
    sibling.merge(ancestor)
    sibling.merge(own)
}

/**
 * A. A route below an ancestor that has one receive interceptor (a route-scoped plugin).
 * Two requests: the first builds, the second does RoutingRoot.kt:154 `if (second.isEmpty) return first`.
 * Returns 1 if the second request found the route's pipeline empty, 0 otherwise. Every interleaving gives 0.
 */
fun litmusLooksEmpty(): Int {
    val phase = PipelinePhase("Transform")
    val ancestor = TallyPipeline(phase)
    ancestor.intercept(phase, marker(1))
    val own = TallyPipeline(phase)
    primeAsSiblingRoute(phase, ancestor, own)
    val node = RouteNodeStandIn(phase, ancestor, own, null)
    var looksEmpty = false
    val first = thread { node.buildPipeline() }
    val second = thread { looksEmpty = node.buildPipeline().isEmpty }
    first.join()
    second.join()
    return if (looksEmpty) 1 else 0
}

/**
 * B. The call pipeline of a route with one handler and no plugins on its ancestors.
 * Two requests: the first builds, the second builds-or-reads and executes; a third request runs after both.
 * Returns 10 * (bits run by the second request) + (bits run by the third). Every interleaving gives 11.
 */
fun litmusHandlerSkipped(): Int {
    val phase = PipelinePhase("Call")
    val ancestor = TallyPipeline(phase)
    val own = TallyPipeline(phase)
    primeAsSiblingRoute(phase, ancestor, own)
    val node = RouteNodeStandIn(phase, ancestor, own, marker(1))
    var code = -1
    val first = thread { node.buildPipeline() }
    val second = thread { code = runCode(node.buildPipeline()) }
    first.join()
    second.join()
    return code * 10 + runCode(node.buildPipeline())
}

/**
 * C. The receive pipeline of a route that has an interceptor of its own (bit 2) below an ancestor with one (bit 1).
 * Same three requests as in B. Every interleaving gives 33.
 */
fun litmusIncompleteListCached(): Int {
    val phase = PipelinePhase("Transform")
    val ancestor = TallyPipeline(phase)
    ancestor.intercept(phase, marker(1))
    val own = TallyPipeline(phase)
    own.intercept(phase, marker(2))
    primeAsSiblingRoute(phase, ancestor, own)
    val node = RouteNodeStandIn(phase, ancestor, own, null)
    var code = -1
    val first = thread { node.buildPipeline() }
    val second = thread { code = runCode(node.buildPipeline()) }
    first.join()
    second.join()
    return code * 10 + runCode(node.buildPipeline())
}

/** Loads and initializes every class the programs use, on one thread, before the checker is installed. */
fun warmUpPipelines() {
    val phase = PipelinePhase("WarmUp")
    val ancestor = TallyPipeline(phase)
    ancestor.intercept(phase, marker(1))
    val own = TallyPipeline(phase)
    own.intercept(phase, marker(2))
    primeAsSiblingRoute(phase, ancestor, own)
    val node = RouteNodeStandIn(phase, ancestor, own, marker(4))
    val pipeline = node.buildPipeline()
    check(!pipeline.isEmpty)
    check(runCode(pipeline) == 7)
    check(runCode(node.buildPipeline()) == 7)
    check(runCode(TallyPipeline(phase)) == 0)
}

class CachedPipelinePublicationLitmusTest {
    private val problems = ArrayList<String>()
    private val startedAt = System.nanoTime()

    private fun elapsedSeconds(): Long = (System.nanoTime() - startedAt) / 1_000_000_000

    private fun exploreProgram(name: String, model: Model, invocations: Int, expected: Int, program: () -> Int) {
        if (elapsedSeconds() > 170) {
            println("==== $name under $model: NOT RUN, ${elapsedSeconds()} s already spent")
            return
        }
        println("==== $name under $model (expected in every execution: $expected)")
        try {
            val e = explore(model, invocations = invocations, block = program)
            println(e)
            println("stats: ${e.stats}")
            println("exhausted=${e.exhausted}, cap=$invocations executions, ${elapsedSeconds()} s since the start")
            if (e.failure != null) problems += "$name: the checker reported a failure"
            if (e.exceptions.isNotEmpty()) problems += "$name: exceptions ${e.exceptions.map { it.toString() }.toSet()}"
            val unexpected = e.distinctValues - expected
            if (unexpected.isNotEmpty()) problems += "$name: outcomes other than $expected: $unexpected"
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            problems += "$name: the exploration itself failed with $t"
        }
    }

    private fun run(model: Model) {
        warmUpPipelines()
        exploreProgram("A isEmpty of the published pipeline", model, 1500, 0) { litmusLooksEmpty() }
        exploreProgram("B handler of the published call pipeline", model, 3000, 11) { litmusHandlerSkipped() }
        exploreProgram("C interceptor list cached by the second request", model, 3000, 33) { litmusIncompleteListCached() }
        check(problems.isEmpty()) { problems.joinToString(separator = "\n", prefix = "\n") }
    }

    /** The three programs on real threads, once each: a sanity check of the expected values, not an exploration. */
    @Test fun classic() {
        warmUpPipelines()
        check(litmusLooksEmpty() == 0)
        check(litmusHandlerSkipped() == 11)
        check(litmusIncompleteListCached() == 33)
    }

    @Test fun sc() = run(Model.SC)
    @Test fun jmm() = run(Model.JMM)
}
