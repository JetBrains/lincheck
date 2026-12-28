// google-ai-edge/gallery @ ec4f562d — ThroughputReferenceStore (worker/DownloadSlowConnectionDetector.kt:185-243):
// the in-memory table of the best recent window rates of the model downloads of the app process, shared by the
// parallel DownloadWorkers (DownloadWorker.kt:588, one process-wide instance) as the reference throughput of the
// relative-stall reconnect rule. KDoc, lines 182-183: "It is thread-safe, as downloads run in parallel. Times are in
// milliseconds from any fixed origin, the same for all callers."
// record() and bestBytesPerSecond() are @Synchronized and share the network-generation check (isCurrent, lines
// 236-242: a newer generation clears the table, an older one is ignored); newConnectionId() is an AtomicLong.
// Small domains make the operations collide: two connections, rates 0/100/200 B/s (0 is ignored, line 202),
// times 0/10/20 ms with a 15 ms TTL (an entry recorded at 0 expires at 20, one recorded at 10 does not),
// generations 0 and 1.
import com.google.ai.edge.gallery.worker.ThroughputReferenceStore
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "conn", gen = IntGen::class, conf = "1:2")
@Param(name = "rate", gen = IntGen::class, conf = "0:2")
@Param(name = "now", gen = IntGen::class, conf = "0:2")
@Param(name = "gen", gen = IntGen::class, conf = "0:1")
class ThroughputReferenceStoreTest {
    private val store = ThroughputReferenceStore(ttlMs = 15)

    /** A new connection asks for its id (RelativeStallDetector.connectionId, line 349). */
    @Operation fun newConnectionId(): Long = store.newConnectionId()

    /** A connection records its window rate (RelativeStallDetector.onBytesRead, lines 412-417). */
    @Operation fun record(
        @Param(name = "conn") conn: Int,
        @Param(name = "rate") rate: Int,
        @Param(name = "now") now: Int,
        @Param(name = "gen") gen: Int,
    ) = store.record(conn.toLong(), rate * 100L, now * 10L, gen.toLong())

    /** A connection asks for the best rate of the other connections (lines 405-409). */
    @Operation fun best(
        @Param(name = "conn") excluded: Int,
        @Param(name = "now") now: Int,
        @Param(name = "gen") gen: Int,
    ): Long? = store.bestBytesPerSecond(excluded.toLong(), now * 10L, gen.toLong())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // A download on the new network clears the table while one still on the old network records
            // and another one on the old network reads.
            addCustomScenario {
                initial { actor(ThroughputReferenceStoreTest::record, 1, 2, 0, 0) }
                parallel {
                    thread {
                        actor(ThroughputReferenceStoreTest::best, 2, 1, 1)
                        actor(ThroughputReferenceStoreTest::record, 2, 1, 1, 1)
                    }
                    thread {
                        actor(ThroughputReferenceStoreTest::record, 2, 2, 1, 0)
                        actor(ThroughputReferenceStoreTest::best, 1, 1, 0)
                    }
                }
                post { actor(ThroughputReferenceStoreTest::best, 1, 2, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
