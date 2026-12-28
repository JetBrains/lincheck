// nacos-client 3.3.1 — ConfigFuzzyWatchContext: the NotifyCenter thread iterates the plain HashSet of watchers
// (notifyWatcher -> calculateListenersToNotify returns the live set for an empty uuid, ConfigFuzzyWatchContext.java:138-149,
// doNotifyWatchers iterates it, lines 171-177) while an application thread adds a watcher without a lock (lines 316-325,
// ConfigFuzzyWatchGroupKeyHolder.java:182). The iteration can fail with ConcurrentModificationException, and then the
// event is delivered to none of the watchers that come after the failure point.
package com.alibaba.nacos.client.config.impl

import com.alibaba.nacos.api.common.Constants
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingFuzzyWatchNotifyCmeTest {
    private val context = ConfigFuzzyWatchContext("hunt", "d*+g+t")

    init {
        // The wrappers are shared by all executions (see the companion): forget the keys notified in earlier ones.
        W1.getSyncGroupKeys().clear()
        W2.getSyncGroupKeys().clear()
    }

    @Operation fun addWatcher1(): Boolean = context.addWatcher(W1)
    @Operation fun addWatcher2(): Boolean = context.addWatcher(W2)

    /** The NotifyCenter thread delivers "config d+g+t was added" to every watcher of the pattern (uuid ""). */
    @Operation fun notifyAdded() =
        context.notifyWatcher(KEY, Constants.ConfigChangedType.ADD_CONFIG, Constants.FUZZY_WATCH_DIFF_SYNC_NOTIFY, "")

    /** Which watchers have received the event (doNotifyWatcher records the key in syncGroupKeys after onEvent). */
    @Operation fun notified(): String =
        "w1=" + W1.getSyncGroupKeys().contains(KEY) + " w2=" + W2.getSyncGroupKeys().contains(KEY)

    // Sequentially notifyAdded() returns normally, and the report is "w1=true w2=false" (notified before w2 was added)
    // or "w1=true w2=true".
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingFuzzyWatchNotifyCmeTest::addWatcher1) }
                parallel {
                    thread { actor(FindingFuzzyWatchNotifyCmeTest::addWatcher2) }
                    thread { actor(FindingFuzzyWatchNotifyCmeTest::notifyAdded) }
                }
                post { actor(FindingFuzzyWatchNotifyCmeTest::notified) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val KEY = "d+g+t"

        // The wrappers draw a random UUID (ConfigFuzzyWatcherWrapper.java:44): create them once, outside the model
        // checker, so that every execution sees the same hash codes.
        val W1 = ConfigFuzzyWatcherWrapper(SilentFuzzyWatcher("w1"))
        val W2 = ConfigFuzzyWatcherWrapper(SilentFuzzyWatcher("w2"))

        // One full round outside the model checker loads and initialises the classes (event, GroupKey, logging).
        init {
            val c = ConfigFuzzyWatchContext("hunt", "d*+g+t")
            c.addWatcher(W1)
            c.addWatcher(W2)
            c.notifyWatcher(KEY, Constants.ConfigChangedType.ADD_CONFIG, Constants.FUZZY_WATCH_DIFF_SYNC_NOTIFY, "")
            check(W1.getSyncGroupKeys().contains(KEY) && W2.getSyncGroupKeys().contains(KEY))
            W1.getSyncGroupKeys().clear()
            W2.getSyncGroupKeys().clear()
        }
    }
}
