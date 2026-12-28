// okhttp-jvm 5.5.1 — okhttp3.internal.dns.RealDnsCache, the implementation of the public okhttp3.DnsCache:
// a lock-free cache entry per DNS question, a CAS loop on an AtomicReference<State> (RealDnsCache.kt:107-270),
// that merges concurrent queries into one network query, serves cached answers and revalidates them.
//
// Contract (DnsCache.kt): "If the cache receives multiple equivalent queries, it combines them into a single query
// on the underlying transport." Every query's callback gets exactly one answer (a response or a failure); a
// canceled query gets its failure, and the network query goes on for the others (RealDnsCache.kt:172-201).
//
// The cache gets a TaskRunner whose backend runs the recorded tasks only when the test drains it, and a manual
// clock. Answers have a TTL of 40 s (revalidation after 38 s); `advance` moves the clock by 39 s, so one advance
// brings a cached answer into its revalidation window and two make it expire. setUp(), the initial part of every
// scenario, builds the cache and its collaborators inside the run (tool gap G1 in RESULT.md) and creates the entry for
// the question, so the parallel part only reads the cache's ConcurrentHashMap.
// TaskRunner and TaskQueue fail verification when Lincheck instruments them (tool gap G2) and run uninstrumented,
// with real `synchronized` monitors: two threads inside them at once could block for real. So in every scenario at
// most one thread can reach the task runner (a query served from the cache, or cancelFirst).
// The operations return nothing: callbacks arrive later (from the network answer or a task), so what is checked
// is the validation function, after the test has drained the tasks and answered every query still in flight.
@file:OptIn(OkHttpInternalApi::class)

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.seconds
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.concurrent.TaskRunner
import okhttp3.internal.dns.DnsQuery
import okhttp3.internal.dns.Question
import okhttp3.internal.dns.RealDnsCache
import okhttp3.internal.dns.TYPE_A
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class IssuedQuery(val query: DnsQuery, val recorder: QueryRecorder)

class RealDnsCacheTest {
    private var backend: RecordingBackend? = null
    private var time: ManualTimeSource? = null
    private var network: FakeNetwork? = null
    private var factory: DnsQuery.Factory? = null
    private var question: Question? = null
    private val issued = ConcurrentLinkedQueue<IssuedQuery>()

    @Operation fun setUp() {
        val b = RecordingBackend()
        val t = ManualTimeSource()
        val n = FakeNetwork()
        val cache = RealDnsCache(
            taskRunner = TaskRunner(b),
            timeSource = t,
            minimumTimeToLive = 10.seconds,
            maximumTimeToLive = 300.seconds,
            failureTimeToLive = 10.seconds,
            revalidateBeforeExpire = 2.seconds,
            maxEntryCount = 10,
        )
        val q = Question("a.test", TYPE_A)
        val f = cache.wrap(n)
        f.newQuery(q) // creates the cache entry; never enqueued
        backend = b
        time = t
        network = n
        question = q
        factory = f
    }

    @Operation fun query() {
        val recorder = QueryRecorder()
        val q = factory!!.newQuery(question!!)
        issued.add(IssuedQuery(q, recorder))
        q.enqueue(recorder)
    }

    @Operation fun respond() {
        network!!.respondOldest(true)
    }

    @Operation fun fail() {
        network!!.respondOldest(false)
    }

    @Operation fun cancelFirst() {
        issued.peek()?.query?.cancel()
    }

    @Operation fun advance() {
        time!!.advance(39.seconds)
    }

    /** After all threads have finished, the tasks run and the network answers what is still in flight. */
    @Validate fun oneAnswerPerQueryAndOneNetworkQueryAtATime() {
        val backend = backend!!
        val network = network!!
        backend.drain()
        while (network.respondOldest(true)) backend.drain()
        backend.drain()
        check(network.maxInFlight.get() <= 1) { "${network.maxInFlight.get()} network queries in flight at once" }
        for (q in issued) {
            check(q.recorder.calls.get() == 1) { "a query callback was called ${q.recorder.calls.get()} times" }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            // A query joins the network query of the first one while it is answered (or is served from the cache).
            addCustomScenario {
                initial { actor(RealDnsCacheTest::setUp); actor(RealDnsCacheTest::query) }
                parallel {
                    thread { actor(RealDnsCacheTest::query) }
                    thread { actor(RealDnsCacheTest::respond) }
                }
            }
            // Two queries race to start the network query; the second thread answers it.
            addCustomScenario {
                initial { actor(RealDnsCacheTest::setUp) }
                parallel {
                    thread { actor(RealDnsCacheTest::query) }
                    thread { actor(RealDnsCacheTest::query); actor(RealDnsCacheTest::respond) }
                }
            }
            // A query races with a failed network query (or is served the cached failure).
            addCustomScenario {
                initial { actor(RealDnsCacheTest::setUp); actor(RealDnsCacheTest::query) }
                parallel {
                    thread { actor(RealDnsCacheTest::query) }
                    thread { actor(RealDnsCacheTest::fail) }
                }
            }
            // A cached answer is in its revalidation window: queries revalidate it while it expires and the
            // revalidation is answered.
            addCustomScenario {
                initial {
                    actor(RealDnsCacheTest::setUp); actor(RealDnsCacheTest::query)
                    actor(RealDnsCacheTest::respond); actor(RealDnsCacheTest::advance)
                }
                parallel {
                    thread { actor(RealDnsCacheTest::query); actor(RealDnsCacheTest::query) }
                    thread { actor(RealDnsCacheTest::advance); actor(RealDnsCacheTest::respond) }
                }
            }
            // The first query is canceled while another one joins and the network answers.
            addCustomScenario {
                initial { actor(RealDnsCacheTest::setUp); actor(RealDnsCacheTest::query) }
                parallel {
                    thread { actor(RealDnsCacheTest::cancelFirst) }
                    thread { actor(RealDnsCacheTest::query); actor(RealDnsCacheTest::respond) }
                }
            }
        }
    }

    @Test fun classic() {
        ThreadDumpWatchdog.start(105)
        Lincheck.runConcurrentTest(options(), this::class.java)
    }
    @Test fun sc() {
        ThreadDumpWatchdog.start(105)
        options().model(Model.SC).checkOrFail(this::class.java)
    }
    @Test fun jmm() {
        ThreadDumpWatchdog.start(105)
        options().model(Model.JMM).checkOrFail(this::class.java)
    }

    companion object {
        init { Shared.touch() }
    }
}
