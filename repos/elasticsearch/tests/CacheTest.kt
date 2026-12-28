// Elasticsearch 9.5.6 — org.elasticsearch.common.cache.Cache ("A simple concurrent cache"):
// 256 HashMap segments behind read/write locks, one LRU list behind `lruLock`,
// and `count()` / `weight()` that read plain fields written under `lruLock`.
import hunt.Case
import hunt.EsBootstrap
import hunt.Hunt
import org.elasticsearch.common.cache.Cache
import org.elasticsearch.common.cache.CacheBuilder
import org.elasticsearch.common.cache.CacheLoader
import org.elasticsearch.common.cache.RemovalListener
import org.elasticsearch.common.cache.RemovalNotification
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Counts the removal notifications the cache issues, by reason. */
class RemovalCounter : RemovalListener<Int, Int> {
    private val invalidated = AtomicInteger()
    private val replaced = AtomicInteger()
    private val evicted = AtomicInteger()

    override fun onRemoval(notification: RemovalNotification<Int, Int>) {
        val reason = notification.removalReason
        if (reason === RemovalNotification.RemovalReason.INVALIDATED) {
            invalidated.incrementAndGet()
        } else if (reason === RemovalNotification.RemovalReason.REPLACED) {
            replaced.incrementAndGet()
        } else {
            evicted.incrementAndGet()
        }
    }

    /** `100 * INVALIDATED + 10 * REPLACED + EVICTED` notifications received so far. */
    fun code(): Int = 100 * invalidated.get() + 10 * replaced.get() + evicted.get()
}

class TimesTen : CacheLoader<Int, Int> {
    override fun load(key: Int): Int = key * 10
}

class CacheTest {
    private val removals = RemovalCounter()
    private val loader = TimesTen()
    private val cache: Cache<Int, Int> = CacheBuilder.builder<Int, Int>().removalListener(removals).build()

    @Operation fun put(key: Int, value: Int) { cache.put(key, value) }
    @Operation fun get(key: Int): Int? = cache.get(key)
    @Operation fun invalidate(key: Int) { cache.invalidate(key) }
    @Operation fun computeIfAbsent(key: Int): Int = cache.computeIfAbsent(key, loader)
    @Operation fun count(): Int = cache.count()

    /** See [RemovalCounter.code]. */
    @Operation fun notifications(): Int = removals.code()

    private fun base(): LincheckSettings = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = Hunt.cap(2000)
        }
    }

    private fun cases(): List<Case> = listOf(
        // An entry is removed from its segment before `put` has linked it into the LRU list.
        Case("put-vs-invalidate") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheTest::put, 1, 1) }
                            thread { actor(CacheTest::invalidate, 1) }
                        }
                        post {
                            actor(CacheTest::get, 1)
                            actor(CacheTest::count)
                            actor(CacheTest::notifications)
                        }
                    }
                }
            }
        },
        // An entry is replaced in its segment before `put` has linked it into the LRU list.
        Case("put-vs-put") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheTest::put, 1, 1) }
                            thread { actor(CacheTest::put, 1, 2) }
                        }
                        post {
                            actor(CacheTest::count)
                            actor(CacheTest::notifications)
                        }
                    }
                }
            }
        },
        // `count()` is a plain read: after this thread's own cache hit it must not report an empty cache.
        Case("count-after-hit") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheTest::put, 1, 1) }
                            thread {
                                actor(CacheTest::get, 1)
                                actor(CacheTest::count)
                            }
                        }
                        post {
                            actor(CacheTest::count)
                        }
                    }
                }
            }
        },
        // Same as the first case with the loading entry point; `invalidate` may have to wait for the load.
        Case("computeIfAbsent-vs-invalidate") {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(CacheTest::computeIfAbsent, 1) }
                            thread { actor(CacheTest::invalidate, 1) }
                        }
                        post {
                            actor(CacheTest::get, 1)
                            actor(CacheTest::count)
                            actor(CacheTest::notifications)
                        }
                    }
                }
            }
        },
    )

    @Test fun classic() = Hunt.run(CacheTest::class.java, null, cases())
    @Test fun sc() = Hunt.run(CacheTest::class.java, Model.SC, cases())
    @Test fun jmm() = Hunt.run(CacheTest::class.java, Model.JMM, cases())

    companion object {
        init {
            // Class initializers and lambda call sites must not run for the first time inside a checked execution.
            EsBootstrap.ensure()
            val warmUp = CacheTest()
            warmUp.put(1, 1)
            warmUp.put(1, 2)
            warmUp.get(1)
            warmUp.get(2)
            warmUp.computeIfAbsent(3)
            warmUp.computeIfAbsent(3)
            warmUp.invalidate(1)
            warmUp.invalidate(3)
            warmUp.count()
            warmUp.notifications()
        }
    }
}
