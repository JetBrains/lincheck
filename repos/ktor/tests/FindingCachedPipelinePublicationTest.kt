// ktor-utils 3.6.1 / ktor-server-core 3.6.1 — candidate: the per-route pipeline is published through the plain field
// RoutingNode.cachedPipeline; a racing request can use it before the builder's writes are visible.
//
// The programs are those of CachedPipelinePublicationLitmusTest (same functions, same order of exploration);
// here the exploration stops at the first execution with an outcome no interleaving has, so that the log holds
// its execution graph.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCachedPipelinePublicationTest {
    private val found = ArrayList<String>()

    private fun report(name: String, e: Exploration<Int>) {
        println(e)
        println("stats: ${e.stats}")
        if (e.exceptions.isNotEmpty() || e.failure != null) found += name
    }

    private fun run(model: Model) {
        warmUpPipelines()

        // A. The second request finds the pipeline of the route empty (Pipeline.isEmpty, as in RoutingRoot.kt:154).
        println("==== A isEmpty of the published pipeline under $model")
        report(
            "A",
            explore(model, invocations = 1500, stopOnException = true) {
                val outcome = litmusLooksEmpty()
                if (outcome != 0) throw IllegalStateException("the published pipeline looks empty")
                outcome
            }
        )

        // B. The second request executes the call pipeline of the route and the handler does not run.
        println("==== B handler of the published call pipeline under $model")
        report(
            "B",
            explore(model, invocations = 3000, stopOnException = true) {
                val outcome = litmusHandlerSkipped()
                if (outcome == 1) throw IllegalStateException("the handler did not run")
                outcome
            }
        )

        check(found.isEmpty()) { "executions with an outcome that no interleaving has: $found" }
    }

    /** The programs on real threads, once each (sanity check only). */
    @Test fun classic() {
        warmUpPipelines()
        check(litmusLooksEmpty() == 0)
        check(litmusHandlerSkipped() == 11)
    }

    @Test fun sc() = run(Model.SC)
    @Test fun jmm() = run(Model.JMM)
}
