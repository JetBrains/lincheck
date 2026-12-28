// Lucene 10.6.1 — concurrent HNSW graph construction: HnswConcurrentMergeBuilder runs two workers
// (HnswGraphBuilders sharing one fixed-size OnHeapHnswGraph and the striped HnswLock) through a TaskExecutor.
// The executor hands the forked task to the second test thread; the builder's own thread runs the other task.
// Nodes publish their neighbour arrays with plain writes (OnHeapHnswGraph.addNode, selectAndLinkDiverse) and
// become reachable through a neighbour's array written under that neighbour's write lock, or through the
// entry-node CAS. After the build the graph must be well formed and every node reachable from the entry node.
package org.apache.lucene.util.hnsw

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import org.apache.lucene.search.TaskExecutor
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Scores ordinals by their distance on a line, 1 / (1 + d^2). */
class HuntLineScorer(private val xs: FloatArray) : UpdateableRandomVectorScorer {
    private var target = 0
    override fun setScoringOrdinal(node: Int) {
        target = node
    }
    override fun score(node: Int): Float {
        val d = xs[target] - xs[node]
        return 1f / (1f + d * d)
    }
    override fun maxOrd(): Int = xs.size
}

class HuntLineScorerSupplier(private val xs: FloatArray) : RandomVectorScorerSupplier {
    override fun scorer(): UpdateableRandomVectorScorer = HuntLineScorer(xs)
    override fun copy(): RandomVectorScorerSupplier = HuntLineScorerSupplier(xs)
}

class HnswConcurrentMergeBuilderTest {
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val builder = newBuilder(pending)

    /** Builds the graph of three points (0, 1, 3) and checks it. */
    @Operation fun build(): String = describe(builder.build(N))

    /** Runs the task the builder forked to the executor, if it has been forked already. */
    @Operation fun help() {
        val task = pending.poll()
        if (task != null) task.run()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 60
            addCustomScenario {
                parallel {
                    thread { actor(HnswConcurrentMergeBuilderTest::build) }
                    thread { actor(HnswConcurrentMergeBuilderTest::help) }
                }
            }
        }
    }

    /**
     * First coverage probe, with the litmus runner (log: out/logs/first-version/...jmmCoverage.log).
     * It does not run: inside explore() the builder is created in the explored code, and the static synchronized
     * InfoStream.getDefault() locks InfoStream.class, an object the checker has not registered
     * (NPE in ObjectTracker.getObjectNumber). Kept for the record; HnswCoverageProbeTest replaces it.
     * Outcome code: 1000 if the graph check failed, plus 100 + 10 * sizeBefore + sizeAfter if the helper ran the
     * forked task (0 if it found none).
     */
    @Test fun jmmCoverage() {
        val e = explore(Model.JMM, invocations = 60) {
            val q = ConcurrentLinkedQueue<Runnable>()
            val b = newBuilder(q)
            val g = b.graph
            var helper = 0
            // A plain Thread with a Runnable, not a Thread subclass (JDK 21, defect L25).
            val t = Thread {
                val task = q.poll()
                if (task != null) {
                    val before = g.size()
                    task.run()
                    helper = 100 + 10 * before + g.size()
                }
            }
            t.start()
            val ok = describe(b.build(N)) == "ok"
            t.join()
            (if (ok) 0 else 1000) + helper
        }
        println(e)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception" }
        for (v in e.values) check(v < 1000) { "malformed graph, outcome " + v }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val N = 3

        fun newBuilder(queue: ConcurrentLinkedQueue<Runnable>): HnswConcurrentMergeBuilder {
            val b = HnswConcurrentMergeBuilder(
                TaskExecutor(Executor { r -> queue.add(r) }),
                2,
                HuntLineScorerSupplier(floatArrayOf(0f, 1f, 3f)),
                2, // M: up to 4 neighbours on level 0, 2 above
                4, // beam width
                OnHeapHnswGraph(2, N),
                null,
            )
            b.setBatchSize(1) // the workers claim one node at a time
            return b
        }

        /** "ok", or the first defect found: a bad neighbour, a missing entry node, an unreachable node. */
        fun describe(g: OnHeapHnswGraph): String {
            if (g.size() != N) return "size " + g.size()
            val entry = g.entryNode()
            if (entry < 0 || entry >= N) return "entry node " + entry
            val levels = g.numLevels()
            for (level in 0 until levels) {
                if (!g.nodeExistAtLevel(level, entry)) return "entry node $entry missing on level $level"
                val seen = BooleanArray(N)
                val stack = IntArray(N)
                var top = 0
                seen[entry] = true
                stack[top++] = entry
                while (top > 0) {
                    val u = stack[--top]
                    val nbrs = g.getNeighbors(level, u)
                    val ids = nbrs.nodes()
                    for (i in 0 until nbrs.size()) {
                        val v = ids[i]
                        if (v < 0 || v >= N || v == u) return "node $u has neighbour $v on level $level"
                        if (!g.nodeExistAtLevel(level, v)) return "node $u links to $v, absent on level $level"
                        for (j in 0 until i) if (ids[j] == v) return "node $u lists $v twice on level $level"
                        if (!seen[v]) {
                            seen[v] = true
                            stack[top++] = v
                        }
                    }
                }
                for (u in 0 until N) {
                    if (g.nodeExistAtLevel(level, u) && !seen[u]) return "node $u unreachable on level $level"
                }
            }
            return "ok"
        }

        // Run the whole build once before Lincheck starts, so that every class is initialised.
        init {
            val q = ConcurrentLinkedQueue<Runnable>()
            val g = newBuilder(q).build(N)
            check(describe(g) == "ok") { describe(g) }
        }
    }
}

/**
 * Coverage probe for HnswConcurrentMergeBuilderTest (a passing `jmm` run prints no statistics).
 * help() returns -1 if nothing was forked (within 40 polls), else 10 * graph size before + graph size after it ran
 * the forked task.
 * Run sequentially, help() can only return -1 (before build) or 33 (after build, when the forked task finds no work
 * left), so any other value fails the test and its report shows an explored execution in which the helper thread's
 * worker inserted nodes while build() ran, together with build()'s verdict on the graph.
 * (A first probe with the litmus runner `explore` crashed the checker, see RESULT.md.)
 */
class HnswCoverageProbeTest {
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val builder = HnswConcurrentMergeBuilderTest.newBuilder(pending)

    @Operation fun build(): String =
        HnswConcurrentMergeBuilderTest.describe(builder.build(HnswConcurrentMergeBuilderTest.N))

    // The helper polls up to 40 times (below the checker's loop bound of 50): a first version polled once, and
    // in all 60 explored executions it either found nothing or ran the forked task after build() had finished.
    @Operation fun help(): Int {
        var task: Runnable? = null
        var polls = 0
        while (task == null && polls < 40) {
            task = pending.poll()
            polls++
        }
        if (task == null) return -1
        val g = builder.graph
        val before = g.size()
        task.run()
        return 10 * before + g.size()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 60
            addCustomScenario {
                parallel {
                    thread { actor(HnswCoverageProbeTest::build) }
                    thread { actor(HnswCoverageProbeTest::help) }
                }
            }
        }
    }

    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
