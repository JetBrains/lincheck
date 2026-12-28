// Elasticsearch 9.5.6 — org.elasticsearch.common.cache.Cache, scenarios that are expected to pass.
// They enter the cache through computeIfAbsent instead of put, because put allocates a Java record
// (org.elasticsearch.core.Tuple), which the experimental checker cannot handle (see CacheTest).
import hunt.Case
import hunt.EsBootstrap
import hunt.Hunt
import org.elasticsearch.common.cache.Cache
import org.elasticsearch.common.cache.CacheBuilder
import org.elasticsearch.common.cache.CacheLoader
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Loads `10 * key` and counts how often it was asked to. */
class CountingLoader : CacheLoader<Int, Int> {
    private val loads = AtomicInteger()

    override fun load(key: Int): Int {
        loads.incrementAndGet()
        return key * 10
    }

    fun loads(): Int = loads.get()
}

class CacheLoadTest {
    private val removals = RemovalCounter()
    private val loader = CountingLoader()
    private val cache: Cache<Int, Int> = CacheBuilder.builder<Int, Int>().removalListener(removals).build()

    @Operation fun computeIfAbsent(key: Int): Int = cache.computeIfAbsent(key, loader)
    @Operation fun get(key: Int): Int? = cache.get(key)
    @Operation fun invalidate(key: Int) { cache.invalidate(key) }
    @Operation fun count(): Int = cache.count()

    /** `100 * INVALIDATED + 10 * REPLACED + EVICTED` removal notifications received so far. */
    @Operation fun notifications(): Int = removals.code()

    /** Number of loader invocations so far. */
    @Operation fun loads(): Int = loader.loads()

    private fun base(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = Hunt.cap(600)
        }
    }

    private fun cases(): List<Case> = listOf(
        // `count()` reads a plain field written under `lruLock`: after this thread's own hit it must not be 0.
        Case("count-after-loaded-hit") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheLoadTest::computeIfAbsent, 1) }
                            thread {
                                actor(CacheLoadTest::get, 1)
                                actor(CacheLoadTest::count)
                            }
                        }
                        post {
                            actor(CacheLoadTest::count)
                        }
                    }
                }
            }
        },
        // An entry that is already linked into the LRU list: a hit that races with its invalidation.
        Case("hit-vs-invalidate") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial {
                            actor(CacheLoadTest::computeIfAbsent, 1)
                        }
                        parallel {
                            thread { actor(CacheLoadTest::get, 1) }
                            thread { actor(CacheLoadTest::invalidate, 1) }
                        }
                        post {
                            actor(CacheLoadTest::get, 1)
                            actor(CacheLoadTest::count)
                            actor(CacheLoadTest::notifications)
                        }
                    }
                }
            }
        },
        // "The load method for a given key will be invoked at most once": the loser of the race waits for the winner.
        Case("load-vs-load") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheLoadTest::computeIfAbsent, 1) }
                            thread { actor(CacheLoadTest::computeIfAbsent, 1) }
                        }
                        post {
                            actor(CacheLoadTest::count)
                            actor(CacheLoadTest::loads)
                        }
                    }
                }
            }
        },
    )

    @Test fun classic() = Hunt.run(CacheLoadTest::class.java, null, cases())
    @Test fun sc() = Hunt.run(CacheLoadTest::class.java, Model.SC, cases())
    @Test fun jmm() = Hunt.run(CacheLoadTest::class.java, Model.JMM, cases())

    companion object {
        init {
            // Class initializers and lambda call sites must not run for the first time inside a checked execution.
            EsBootstrap.ensure()
            val warmUp = CacheLoadTest()
            warmUp.computeIfAbsent(1)
            warmUp.computeIfAbsent(1)
            warmUp.get(1)
            warmUp.get(2)
            warmUp.invalidate(1)
            warmUp.count()
            warmUp.notifications()
            warmUp.loads()
            warmUpWaitingPath(warmUp.cache)
        }

        /**
         * Makes one computeIfAbsent wait for another one's load, which no single-threaded warm-up reaches.
         * The helper threads must not touch this class: it is still being initialized by the calling thread.
         */
        private fun warmUpWaitingPath(cache: Cache<Int, Int>) {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val slow = CacheLoader<Int, Int> { key ->
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                key * 10
            }
            val loading = Thread { cache.computeIfAbsent(2, slow) }
            loading.start()
            started.await(5, TimeUnit.SECONDS)
            val waiting = Thread { cache.computeIfAbsent(2, slow) }
            waiting.start()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (waiting.state != Thread.State.WAITING && System.nanoTime() < deadline) {
                Thread.onSpinWait()
            }
            release.countDown()
            loading.join(5000)
            waiting.join(5000)
        }
    }
}
