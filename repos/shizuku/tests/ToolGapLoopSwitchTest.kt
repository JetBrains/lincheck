// Verifier's reduction of the testing agent's TG1 ("classic cannot replay interleavings in tests that iterate a
// HashMap": SetFixedOtherDirTest.classic PASS with 908 "Cannot reproduce the interleaving" warnings although sc/jmm
// show the outcome). No Shizuku code in checks 1-5; check 6 is the agent's SetFixedOtherDirTest scenario.
//
// The program of checks 1-4: writer() does step A under `lock`, then step B under `inner`. reader() walks a table of
// int slots under `lock` (a bounded scan shaped like HashMap's bucket walk, its index loaded in the loop's first
// block, so the await-loop analysis does not flag it) and reads A; then it reads B under `inner`. Sequentially
// reader() is always 0; 1 means it ran entirely between A and B, which takes one context switch (the writer stops
// after A). The classic checker forces a thread switch at every 10th iteration of any loop
// (loopIterationsBeforeThreadSwitch, LoopDetector.kt:262). In the scan the only other thread is the writer, parked
// just before taking `inner`; it takes `inner` before the reader can read B, so the reader then waits for B.
//   1 scan16-in-lock            16 slots (15 iterations): expected PASS, the miss
//   2 scan16-in-lock-switch100  the same with loopIterationsBeforeThreadSwitch = 100: expected FAIL (a real interleaving)
//   3 scan8-in-lock             8 slots (7 iterations): expected FAIL
//   4 scan16-no-lock            the scan before `lock` instead of inside it: the writer can still be stopped after A
//   5 hashmap-in-lock           the JDK loop itself: ArrayList(map.entries) of a synchronizedMap(HashMap) under its lock
//   6 SetFixedOtherDir-switch100  the agent's SetFixedOtherDirTest scenario with loopIterationsBeforeThreadSwitch = 100
// Every check prints "TOOLGAP begin check=..." and "TOOLGAP check=... outcome=..." lines; the warnings of a check are
// the lines between them. The @Test method fails when the miss is shown (check 1 PASS and check 2 FAIL).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.Collections
import kotlin.reflect.KFunction

class LoopSwitchScan16 {
    private val lock = Any()
    private val inner = Any()
    private val table = IntArray(16).also { it[15] = 1 }
    private var registered = false
    private var filled = false

    @Operation fun writer() {
        synchronized(lock) { registered = true }
        synchronized(inner) { filled = true }
    }

    @Operation fun reader(): Int {
        val r = synchronized(lock) { scan(); registered }
        val f = synchronized(inner) { filled }
        return if (r && !f) 1 else 0
    }

    private fun scan(): Int {
        var i = 0
        while (i < table.size && table[i] == 0) i++
        return i
    }
}

class LoopSwitchScan8 {
    private val lock = Any()
    private val inner = Any()
    private val table = IntArray(8).also { it[7] = 1 }
    private var registered = false
    private var filled = false

    @Operation fun writer() {
        synchronized(lock) { registered = true }
        synchronized(inner) { filled = true }
    }

    @Operation fun reader(): Int {
        val r = synchronized(lock) { scan(); registered }
        val f = synchronized(inner) { filled }
        return if (r && !f) 1 else 0
    }

    private fun scan(): Int {
        var i = 0
        while (i < table.size && table[i] == 0) i++
        return i
    }
}

class LoopSwitchScan16NoLock {
    private val lock = Any()
    private val inner = Any()
    private val table = IntArray(16).also { it[15] = 1 }
    private var registered = false
    private var filled = false

    @Operation fun writer() {
        synchronized(lock) { registered = true }
        synchronized(inner) { filled = true }
    }

    @Operation fun reader(): Int {
        scan()
        val r = synchronized(lock) { registered }
        val f = synchronized(inner) { filled }
        return if (r && !f) 1 else 0
    }

    private fun scan(): Int {
        var i = 0
        while (i < table.size && table[i] == 0) i++
        return i
    }
}

/** As SetFixedApkObservers.stop: a copy of a synchronizedMap's entries taken under the map's lock. */
class LoopSwitchHashMap {
    private val map: MutableMap<String, Int> = Collections.synchronizedMap(HashMap())
    private val inner = Any()
    private var filled = false

    @Operation fun writer() {
        map.put("/data/app/p2", 2)
        synchronized(inner) { filled = true }
    }

    @Operation fun reader(): Int {
        val n = synchronized(map) { ArrayList(map.entries).size }
        val f = synchronized(inner) { filled }
        return if (n == 1 && !f) 1 else 0
    }
}

class ToolGapLoopSwitchTest {
    private class Check(val name: String, val cls: Class<*>, val settings: LincheckSettings)

    private fun twoOps(reader: KFunction<*>, writer: KFunction<*>, switchAfter: Int) = LincheckSettings {
        modelChecking { loopDetection { loopIterationsBeforeThreadSwitch = switchAfter } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(reader) }
                    thread { actor(writer) }
                }
            }
        }
    }

    private fun setFixedOtherDir(switchAfter: Int) = LincheckSettings {
        modelChecking { loopDetection { loopIterationsBeforeThreadSwitch = switchAfter } }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(SetFixedOtherDirTest::start, 2, 2) }
                parallel {
                    thread { actor(SetFixedOtherDirTest::stop, 2) }
                    thread { actor(SetFixedOtherDirTest::start, 3, 3) }
                }
                post { actor(SetFixedOtherDirTest::state) }
            }
        }
    }

    @Test fun classic() {
        val checks = listOf(
            Check("scan16-in-lock", LoopSwitchScan16::class.java,
                twoOps(LoopSwitchScan16::reader, LoopSwitchScan16::writer, 10)),
            Check("scan16-in-lock-switch100", LoopSwitchScan16::class.java,
                twoOps(LoopSwitchScan16::reader, LoopSwitchScan16::writer, 100)),
            Check("scan8-in-lock", LoopSwitchScan8::class.java,
                twoOps(LoopSwitchScan8::reader, LoopSwitchScan8::writer, 10)),
            Check("scan16-no-lock", LoopSwitchScan16NoLock::class.java,
                twoOps(LoopSwitchScan16NoLock::reader, LoopSwitchScan16NoLock::writer, 10)),
            Check("hashmap-in-lock", LoopSwitchHashMap::class.java,
                twoOps(LoopSwitchHashMap::reader, LoopSwitchHashMap::writer, 10)),
            Check("SetFixedOtherDir-switch100", SetFixedOtherDirTest::class.java, setFixedOtherDir(100)),
        )
        val outcomes = LinkedHashMap<String, String>()
        for (c in checks) {
            println("TOOLGAP begin check=${c.name}")
            val start = System.nanoTime()
            val outcome = try {
                Lincheck.runConcurrentTest(c.settings, c.cls)
                "PASS"
            } catch (t: Throwable) {
                println(t.message)
                if ("Invalid execution results" in "${t.message}") "FAIL-RESULTS" else "FAIL-OTHER:${t.javaClass.simpleName}"
            }
            outcomes[c.name] = outcome
            println("TOOLGAP check=${c.name} outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000}")
        }
        if (outcomes["scan16-in-lock"] == "PASS" && outcomes["scan16-in-lock-switch100"] == "FAIL-RESULTS")
            throw AssertionError("tool gap reproduced: $outcomes")
    }
}
