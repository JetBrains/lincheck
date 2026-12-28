// nacos-client 3.3.1 — ConfigFuzzyWatchContext (the client's state of one fuzzy-watch pattern of the config service).
// Its watchers live in a plain java.util.HashSet (ConfigFuzzyWatchContext.java:119) and addWatcher() adds to it without
// a lock (lines 316-325). ConfigFuzzyWatchGroupKeyHolder.registerFuzzyWatcher() — the path of
// ConfigService.fuzzyWatch() — calls it from the application thread without a lock (ConfigFuzzyWatchGroupKeyHolder.java:182),
// while removeFuzzyWatcher() does lock the context (line 290) and the naming twin registers under the context's lock
// (NamingFuzzyWatchServiceListHolder.java:155). Two threads registering a watcher for the same pattern can lose one.
package com.alibaba.nacos.client.config.impl

import com.alibaba.nacos.api.config.listener.ConfigFuzzyWatchChangeEvent
import com.alibaba.nacos.api.config.listener.FuzzyWatchEventWatcher
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.Executor

/** An application fuzzy watcher that ignores its events; only its identity matters. */
class SilentFuzzyWatcher(private val name: String) : FuzzyWatchEventWatcher {
    override fun onEvent(event: ConfigFuzzyWatchChangeEvent?) {}
    override fun getExecutor(): Executor? = null
    override fun toString(): String = name
}

class FindingFuzzyWatchLostWatcherTest {
    private val context = ConfigFuzzyWatchContext("hunt", "d*+g+t")

    @Operation fun addWatcher1(): Boolean = context.addWatcher(W1)
    @Operation fun addWatcher2(): Boolean = context.addWatcher(W2)

    /** Which watchers the context will notify (membership, not the set's size counter). */
    @Operation fun registered(): String {
        val set = context.getConfigFuzzyWatcherWrappers()
        return "w1=" + set.contains(W1) + " w2=" + set.contains(W2)
    }

    // Sequentially both adds return true and the report is "w1=true w2=true".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingFuzzyWatchLostWatcherTest::addWatcher1) }
                    thread { actor(FindingFuzzyWatchLostWatcherTest::addWatcher2) }
                }
                post { actor(FindingFuzzyWatchLostWatcherTest::registered) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // The wrappers draw a random UUID (ConfigFuzzyWatcherWrapper.java:44): create them once, outside the model
        // checker, so that every execution sees the same hash codes. They are immutable in this test.
        val W1 = ConfigFuzzyWatcherWrapper(SilentFuzzyWatcher("w1"))
        val W2 = ConfigFuzzyWatcherWrapper(SilentFuzzyWatcher("w2"))

        init {
            val c = ConfigFuzzyWatchContext("hunt", "d*+g+t")
            check(c.addWatcher(W1) && c.addWatcher(W2) && c.getConfigFuzzyWatcherWrappers().size == 2)
        }
    }
}
