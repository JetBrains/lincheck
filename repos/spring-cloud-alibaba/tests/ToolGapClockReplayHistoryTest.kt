// Verifier's second reduction attempt of the testing agent's tool gap 1 (the first one, ToolGapIgnoredClockWriteTest,
// passed in all four shapes). The agent's minimizer stopped at `add(2) || size()` on NacosRefreshHistory
// (out/logs/com.alibaba.cloud.nacos.refresh.NacosRefreshHistoryTest.sc.log, Scenario 9). Every variant runs that
// two-thread scenario under sc and prints one TOOLGAP line; the method fails when any variant fails.
//   library/agentSet   NacosRefreshHistory with the agent's guarantees (ignoreTimestampAndDigest): the agent's failure
//   library/sdfOnly    NacosRefreshHistory with only java.text.SimpleDateFormat allMethods().ignore()
//   copy/agentSet      a Kotlin copy of the history's add (ThreadLocal<DateFormat> + format(new Date()) + LinkedList)
//   copyNoList         the copy without the LinkedList (the formatted time goes into a plain field)
//   copyNoFormat       the copy without the format call (ThreadLocal.get only, then the LinkedList)
package com.alibaba.cloud.nacos.refresh

import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedList
import kotlin.reflect.KFunction

class ReplayLibraryAddSize : RefreshHistoryOps() {
    @Operation fun add2() = doAdd(2)
    @Operation fun size(): Int = doSize()
}

class ReplayCopyAddSize {
    private val records = LinkedList<String>()
    private val format = ThreadLocal.withInitial<DateFormat> { SimpleDateFormat("yyyy-MM-dd HH:mm:ss") }
    @Operation fun add2() { records.addFirst(format.get().format(Date()) + "/2") }
    @Operation fun size(): Int = records.size
}

class ReplayCopyNoList {
    @Volatile private var last: String? = null
    private val format = ThreadLocal.withInitial<DateFormat> { SimpleDateFormat("yyyy-MM-dd HH:mm:ss") }
    @Operation fun add2() { last = format.get().format(Date()) + "/2" }
    @Operation fun size(): Int = if (last == null) 0 else 1
}

class ReplayCopyNoFormat {
    private val records = LinkedList<String>()
    private val format = ThreadLocal.withInitial<DateFormat> { SimpleDateFormat("yyyy-MM-dd HH:mm:ss") }
    @Operation fun add2() { format.get(); records.addFirst("2") }
    @Operation fun size(): Int = records.size
}

class ToolGapClockReplayHistoryTest {
    private fun options(add: KFunction<*>, size: KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(add) }
                    thread { actor(size) }
                }
            }
        }
    }

    private fun LincheckSettings.sdfOnly(): LincheckSettings = apply {
        modelChecking {
            addGuarantee(forClasses { it == "java.text.SimpleDateFormat" }.allMethods().ignore())
        }
    }

    @Test
    fun variants() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "library/agentSet/sc" to {
                options(ReplayLibraryAddSize::add2, ReplayLibraryAddSize::size).ignoreTimestampAndDigest()
                    .model(Model.SC).checkOrFail(ReplayLibraryAddSize::class.java)
            },
            "library/sdfOnly/sc" to {
                options(ReplayLibraryAddSize::add2, ReplayLibraryAddSize::size).sdfOnly()
                    .model(Model.SC).checkOrFail(ReplayLibraryAddSize::class.java)
            },
            "copy/agentSet/sc" to {
                options(ReplayCopyAddSize::add2, ReplayCopyAddSize::size).ignoreTimestampAndDigest()
                    .model(Model.SC).checkOrFail(ReplayCopyAddSize::class.java)
            },
            "copyNoList/agentSet/sc" to {
                options(ReplayCopyNoList::add2, ReplayCopyNoList::size).ignoreTimestampAndDigest()
                    .model(Model.SC).checkOrFail(ReplayCopyNoList::class.java)
            },
            "copyNoFormat/agentSet/sc" to {
                options(ReplayCopyNoFormat::add2, ReplayCopyNoFormat::size).ignoreTimestampAndDigest()
                    .model(Model.SC).checkOrFail(ReplayCopyNoFormat::class.java)
            },
        )
        val failed = mutableListOf<String>()
        for ((name, run) in runs) {
            println("TOOLGAP begin run=$name")
            val outcome = try {
                run()
                "PASS"
            } catch (t: Throwable) {
                println(t.message)
                failed += name
                "FAIL"
            }
            println("TOOLGAP run=$name outcome=$outcome")
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap reproduced under $failed")
    }
}
