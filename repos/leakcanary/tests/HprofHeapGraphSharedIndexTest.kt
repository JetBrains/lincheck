// LeakCanary main @7534888 (unreleased) — shark.HprofHeapGraph read from several threads, as in HprofHeapGraphReadTest,
// rebuilt after that test's runs gave no result (RESULT.md, G2 and G3): the index is built once, outside the checked
// executions, and every invocation opens a fresh graph on it with HprofIndex.openHeapGraph() (a new record cache, a
// new reader pool, a new source). That is the documented split: "Building an index ... should happen on a single
// thread, but the index that comes out of it is read only and can then be read from several threads at the same time"
// (HprofInMemoryIndex.kt:72-73). Invocations are fewer and may take up to 100 s, because the first one instruments the
// shark and okio classes it meets.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import shark.ByteArraySourceProvider
import shark.CancelSignal
import shark.HprofHeader
import shark.HprofHeapGraph
import shark.HprofIndex

/** The index of [TinyHeapDump], built once, with a non-NEVER cancel signal as RealHeapAnalysisJob passes one. */
object SharedTinyIndex {
    val index: HprofIndex = run {
        // Static, read when a graph is opened: set once, before the first graph.
        HprofHeapGraph.INTERNAL_LRU_CACHE_SIZE = 1
        val provider = ByteArraySourceProvider(TinyHeapDump.bytes)
        val header = provider.openStreamingSource().use { HprofHeader.parseHeaderOf(it) }
        HprofIndex.indexRecordsOf(provider, header, cancelSignal = CancelSignal { null })
    }
}

@Param(name = "k", gen = IntGen::class, conf = "0:2")
class HprofHeapGraphSharedIndexTest {
    private val graph = SharedTinyIndex.index.openHeapGraph()

    private fun valueOf(objectId: Long): Int =
        graph.findObjectById(objectId).asInstance!![TinyHeapDump.HOLDER, "value"]!!.value.asInt!!

    /** Reads one record: holder k. */
    @Operation fun value(@Param(name = "k") k: Int): Int = valueOf(TinyHeapDump.holderIds[k])

    /** Reads two records: holder k, then the holder its `next` field points to. */
    @Operation fun nextValue(@Param(name = "k") k: Int): Int {
        val next = graph.findObjectById(TinyHeapDump.holderIds[k]).asInstance!![TinyHeapDump.HOLDER, "next"]!!
            .value.asObjectId!!
        return valueOf(next)
    }

    private fun options() = LincheckSettings {
        invocationTimeoutMs = 100_000
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 100
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads miss the cache twice and read through two pooled record readers at the same time.
            addCustomScenario {
                parallel {
                    thread { actor(HprofHeapGraphSharedIndexTest::nextValue, 0) }
                    thread { actor(HprofHeapGraphSharedIndexTest::nextValue, 1) }
                }
                post { actor(HprofHeapGraphSharedIndexTest::value, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Reads the dump once, single threaded and outside the checked executions.
            SharedTinyIndex.index.openHeapGraph().use { graph ->
                val values = TinyHeapDump.holderIds.map { id ->
                    graph.findObjectById(id).asInstance!![TinyHeapDump.HOLDER, "value"]!!.value.asInt!!
                }
                check(values == listOf(10, 11, 12)) { "unexpected values $values" }
            }
        }
    }
}
