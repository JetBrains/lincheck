// spring-cloud-alibaba 2025.1.0.0 (spring-alibaba-nacos-config) — NacosRefreshHistory, the list of the last 20 config
// refreshes. NacosContextRefresher's Nacos config listener appends to it on a Nacos notification thread
// (NacosContextRefresher.java:125, addRefreshRecord) and the actuator endpoint `nacosconfig` hands the live list to the
// JSON writer on an HTTP thread (NacosConfigEndpoint.java:70, getRecords). The list is a plain java.util.LinkedList
// (NacosRefreshHistory.java:40) and nothing in the class takes a lock (lines 71-81).
// The test is in the library's package because the elements (NacosRefreshHistory.Record) are package-private.
package com.alibaba.cloud.nacos.refresh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * The timestamp of a record comes from a per-thread SimpleDateFormat (NacosRefreshHistory.java:42-43, 72), and the
 * constructor looks up an MD5 MessageDigest (line 49) that an empty content never uses (lines 84-86). Both are
 * thousands of JDK steps on objects no other thread sees; they run as ignored sections, which hides no shared access
 * of the history (its list is touched only by LinkedList's own methods).
 */
fun LincheckSettings.ignoreTimestampAndDigest(): LincheckSettings = apply {
    modelChecking {
        addGuarantee(forClasses { it == "java.lang.ThreadLocal" }.methods("get").ignore())
        addGuarantee(forClasses { it == "java.text.DateFormat" || it == "java.text.SimpleDateFormat" }.allMethods().ignore())
        addGuarantee(forClasses { it == "java.security.MessageDigest" }.methods("getInstance").ignore())
    }
}

/**
 * The guarantees of the finding tests. Under sc/jmm the first set fails with replay errors
 * (out/logs/com.alibaba.cloud.nacos.refresh.NacosRefreshHistoryTest.{sc,jmm}.log, ToolGapIgnoredSectionClockTest):
 * the SimpleDateFormat constructor inside the ignored ThreadLocal.get reads the real clock
 * (SimpleDateFormat.initializeDefaultCentury) and the experimental checker records the Date it writes. So only
 * DateFormat.format (which reads no clock) and the digest lookup are named here; the per-thread SimpleDateFormat is
 * built in analysed code, where the clock is Lincheck's constant. In the runs the format guarantee did not take
 * effect (the classic trace of FindingRefreshHistoryReadDuringAddTest shows SimpleDateFormat.format analysed; the
 * first set, which also names java.text.SimpleDateFormat, hid it), which only costs time. Under sc/jmm this set meets
 * another gap: Locale.getDefault() throws NullPointerException in the SimpleDateFormat constructor (a static read as
 * null, the easyexcel G2 family).
 */
fun LincheckSettings.ignoreFormatAndDigest(): LincheckSettings = apply {
    modelChecking {
        addGuarantee(forClasses { it == "java.text.DateFormat" }.methods("format").ignore())
        addGuarantee(forClasses { it == "java.security.MessageDigest" }.methods("getInstance").ignore())
    }
}

/** The operations of every NacosRefreshHistory test. */
abstract class RefreshHistoryOps {
    private val history = NacosRefreshHistory()

    /** What the config listener does on a change; an empty content records no MD5 (lines 84-86). */
    protected fun doAdd(id: Int) = history.addRefreshRecord(Integer.toString(id), "DEFAULT_GROUP", "")

    /** What the endpoint's JSON writer does with the list it gets from getRecords(): iterate it. */
    protected fun doRecords(): List<String> {
        val out = ArrayList<String>()
        for (r in history.records) out.add(r.dataId)
        return out
    }

    protected fun doSize(): Int = history.records.size

    companion object {
        init {
            // Class initialisation (loggers, Record, the date-format classes) before the model checker starts.
            val h = NacosRefreshHistory()
            h.addRefreshRecord("1", "DEFAULT_GROUP", "")
            check(h.records.size == 1 && h.records.first.dataId == "1")
        }
    }
}

@Param(name = "id", gen = IntGen::class, conf = "2:3")
class NacosRefreshHistoryTest : RefreshHistoryOps() {
    @Operation fun add(@Param(name = "id") id: Int) = doAdd(id)
    @Operation fun records(): List<String> = doRecords()
    @Operation fun size(): Int = doSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }.ignoreTimestampAndDigest()

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
