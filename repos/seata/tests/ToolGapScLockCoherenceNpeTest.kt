// Probe for the `sc` crash of FindingConsistentHashSelectTest: NullPointerException in
// CoherenceOrder$Entry.position (CoherenceOrder.kt:87), reached from EventStructure.canAppendLockResponse when a
// thread enters `synchronized` in ConsistentHashSelectorWrapper.getSelector, followed by "Expected to replay event"
// and ~90 000 "Check failed" errors at the monitor exit (out/logs/singleton-lists/FindingConsistentHashSelectTest.sc.log, the first version of that test).
//
// ScLockCopy* is a Kotlin copy of the locking structure of seata's ConsistentHashLoadBalance
// (ConsistentHashLoadBalance.java:57-103): a lazily created wrapper (double-checked under the balancer's monitor) and a
// selector rebuilt under the wrapper's monitor in two volatile writes, read without the lock. The selector is a
// TreeMap of 10 entries, as with VIRTUAL_NODES_NUM = 10. ScLockCopyTest keys it by String.hashCode (no java.security
// code); ScLockDigestTest by SHA-256 through one MessageDigest per selector, like the library's SHA256Hash.
// Both copies have the library's race, so `sc` should report invalid results; the question is whether it crashes.
// ScLockDigestPairTest is ScLockDigestTest with the two-server lists of the final FindingConsistentHashSelectTest,
// whose `sc` run reports a false hang at the monitorenter instead of the crash (thread 1 finished, the monitor is
// free, thread 2 is inside Lincheck's Injections.lock).
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.TreeMap

class CopySelector(invokers: List<String>, sha: Boolean) {
    private val virtual = TreeMap<Long, String>()
    // Like seata's SHA256Hash (ConsistentHashLoadBalance.java:128-150): one MessageDigest per selector.
    private val digest: MessageDigest? = if (sha) MessageDigest.getInstance("SHA-256") else null
    init {
        for (invoker in invokers) {
            var i = 0
            while (i < 10) { virtual[hash(invoker + i)] = invoker; i++ }
        }
    }
    private fun hash(key: String): Long {
        val d = digest ?: return key.hashCode().toLong()
        d.reset()
        d.update(key.toByteArray())
        val bytes = d.digest(key.toByteArray(StandardCharsets.UTF_8))
        var h = 0L
        var i = 0
        while (i < 8) { h = (h shl 8) or (bytes[i].toLong() and 0xff); i++ }
        return h
    }
    fun select(key: String): String {
        val tail = virtual.tailMap(hash(key))
        return virtual[if (tail.isEmpty()) virtual.firstKey() else tail.firstKey()]!!
    }
}

class CopyWrapper(sel: CopySelector, inv: List<String>, private val sha: Boolean) {
    @Volatile private var selector: CopySelector = sel
    @Volatile private var invokers: Set<String> = HashSet(inv)

    fun getSelector(inv: List<String>): CopySelector {
        if (!same(inv)) {
            synchronized(this) {
                if (!same(inv)) {
                    selector = CopySelector(inv, sha)
                    invokers = HashSet(inv)
                }
            }
        }
        return selector
    }

    private fun same(inv: List<String>): Boolean {
        if (inv.size != invokers.size) return false
        for (x in inv) if (!invokers.contains(x)) return false
        return true
    }
}

class CopyBalancer(private val sha: Boolean) {
    @Volatile private var wrapper: CopyWrapper? = null
    fun select(inv: List<String>, key: String): String {
        if (wrapper == null) {
            synchronized(this) {
                if (wrapper == null) wrapper = CopyWrapper(CopySelector(inv, sha), inv, sha)
            }
        }
        return wrapper!!.getSelector(inv).select(key)
    }
}

abstract class ScLockProbeBase(private val sha: Boolean, private val pairs: Boolean = false) {
    private var lb: CopyBalancer? = null
    private var listA: List<String>? = null
    private var listB: List<String>? = null

    fun doSetUp() {
        lb = CopyBalancer(sha)
        if (pairs) {
            listA = listOf("10.0.0.1:8091", "10.0.0.2:8091")
            listB = listOf("10.0.0.1:8091", "10.0.0.3:8091")
        } else {
            listA = Collections.singletonList("10.0.0.1:8091")
            listB = Collections.singletonList("10.0.0.2:8091")
        }
    }
    fun doSelectA(): String = lb!!.select(listA!!, if (pairs) "10.0.0.1:8091:9" else "xid-7")
    fun doSelectB(): String = lb!!.select(listB!!, if (pairs) "10.0.0.1:8091:9" else "xid-7")
}

class ScLockCopyTest : ScLockProbeBase(false) {
    @Operation fun setUp() = doSetUp()
    @Operation fun selectA(): String = doSelectA()
    @Operation fun selectB(): String = doSelectB()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(ScLockCopyTest::setUp); actor(ScLockCopyTest::selectA) }
                parallel { thread { actor(ScLockCopyTest::selectB) }; thread { actor(ScLockCopyTest::selectA) } }
                post { actor(ScLockCopyTest::selectA) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}

class ScLockDigestTest : ScLockProbeBase(true) {
    @Operation fun setUp() = doSetUp()
    @Operation fun selectA(): String = doSelectA()
    @Operation fun selectB(): String = doSelectB()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(ScLockDigestTest::setUp); actor(ScLockDigestTest::selectA) }
                parallel { thread { actor(ScLockDigestTest::selectB) }; thread { actor(ScLockDigestTest::selectA) } }
                post { actor(ScLockDigestTest::selectA) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}

class ScLockDigestPairTest : ScLockProbeBase(true, pairs = true) {
    @Operation fun setUp() = doSetUp()
    @Operation fun selectA(): String = doSelectA()
    @Operation fun selectB(): String = doSelectB()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(ScLockDigestPairTest::setUp); actor(ScLockDigestPairTest::selectA) }
                parallel { thread { actor(ScLockDigestPairTest::selectB) }; thread { actor(ScLockDigestPairTest::selectA) } }
                post { actor(ScLockDigestPairTest::selectA) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}
