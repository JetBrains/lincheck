// Apktool 3.0.3 (org.apktool:apktool-lib) — ResId.of(int): the factory of resource ids interns every id in one
// process-wide cache, a plain java.util.HashMap filled with computeIfAbsent (ResId.java:25, 33-35):
//
//     private static final Map<Integer, ResId> sCache = new HashMap<>();
//     public static ResId of(int id) { return id != 0 ? sCache.computeIfAbsent(id, ResId::new) : NULL; }
//
// Every resource decode (ApkDecoder -> ResDecoder -> ResTable/BinaryResourceParser, e.g. BinaryResourceParser.java:439
// for every entry of resources.arsc) and every framework install (Framework.java:117-119) resolves its ids through it,
// so two independent ApkDecoder instances that work at the same time in one JVM — a Gradle or IDE plugin, a server
// that decodes several APKs in parallel — share the unsynchronised map.
// HashMap.computeIfAbsent reads modCount, runs the mapping function and throws ConcurrentModificationException when
// modCount moved in between; another thread's insertion moves it. Two threads asking for two new ids is enough.
//
// One custom scenario: two threads each ask for one id that is not cached yet.
import brut.androlib.res.table.ResId
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class FindingResIdConcurrentOfTest {
    init {
        // The cache is static and survives between invocations: forget the two ids so that every invocation
        // inserts them again (two O(1) removals, no loop over the table).
        CACHE.remove(ID_A)
        CACHE.remove(ID_B)
    }

    /** The resource id that ResId.of returns, as an int; a sequential run always returns [id]. */
    @Operation fun of(id: Int): Int = ResId.of(id).toInt()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingResIdConcurrentOfTest::of, ID_A) }
                    thread { actor(FindingResIdConcurrentOfTest::of, ID_B) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Without Lincheck: two real threads resolve disjoint fresh ids (even and odd) through ResId.of, as two decoders
     * of different APKs would. Phase A: 40 rounds of 5,000 calls per thread; phase B: one round of 200,000 calls per
     * thread; then one thread looks every id up in the cache. A sequential run throws none and finds every id.
     * Threads that do not finish within 30 seconds are reported with their stack traces.
     */
    @Test fun realThreads() {
        val cme = AtomicInteger()
        val other = ConcurrentHashMap<String, Int>()
        val wrong = AtomicInteger()
        val hangs = ArrayList<String>()
        val t0 = System.nanoTime()

        fun round(base: Int, perThread: Int): Boolean {
            val start = CountDownLatch(1)
            val threads = (0..1).map { offset ->
                Thread {
                    start.await()
                    for (i in 0 until perThread) {
                        val id = base + 2 * i + offset
                        try {
                            if (ResId.of(id).toInt() != id) wrong.incrementAndGet()
                        } catch (e: ConcurrentModificationException) {
                            cme.incrementAndGet()
                        } catch (e: Throwable) {
                            other.merge(e.javaClass.name, 1, Int::plus)
                        }
                    }
                }.apply { isDaemon = true }
            }
            threads.forEach { it.start() }
            start.countDown()
            return awaitAll(threads, "round base=0x${Integer.toHexString(base)}", hangs)
        }

        var roundsA = 0
        for (r in 0 until 40) {
            if (!round(0x01000000 + r * 10_000, 5_000)) break
            roundsA++
        }
        val cmeA = cme.get()
        val finishedB = roundsA == 40 && round(0x02000000, 200_000)
        val cmeB = cme.get() - cmeA

        // Look every id of both phases up from one thread.
        val found = AtomicInteger()
        val scan = Thread {
            for (r in 0 until roundsA) for (i in 0 until 10_000) if (CACHE.containsKey(0x01000000 + r * 10_000 + i)) found.incrementAndGet()
            if (finishedB) for (i in 0 until 400_000) if (CACHE.containsKey(0x02000000 + i)) found.incrementAndGet()
        }.apply { isDaemon = true }
        scan.start()
        val scanned = awaitAll(listOf(scan), "lookup scan", hangs)
        val expected = roundsA * 10_000 + (if (finishedB) 400_000 else 0)

        val ms = (System.nanoTime() - t0) / 1_000_000
        println("REAL_THREADS phaseA rounds=$roundsA/40 calls=${roundsA * 10_000} cme=$cmeA")
        println("REAL_THREADS phaseB finished=$finishedB calls=400000 cme=$cmeB")
        println("REAL_THREADS other=$other wrong=${wrong.get()} scanFinished=$scanned found=${found.get()}/$expected " +
            "millis=$ms")
        for (h in hangs) println("REAL_THREADS hang: $h")
        check(cme.get() == 0 && other.isEmpty() && wrong.get() == 0 && hangs.isEmpty()) {
            "ResId.of failed under two real threads"
        }
    }

    private fun awaitAll(threads: List<Thread>, what: String, hangs: MutableList<String>): Boolean {
        threads.forEach { it.join(30_000) }
        val alive = threads.filter { it.isAlive }
        for (t in alive) {
            hangs += "$what: thread ${t.name} still running after 30 s:\n  " + t.stackTrace.take(12).joinToString("\n  ")
        }
        return alive.isEmpty()
    }

    companion object {
        // Two ids of the main package (0x7f), type 0x01, entries 2 and 3.
        const val ID_A = 0x7f010002
        const val ID_B = 0x7f010003

        @Suppress("UNCHECKED_CAST")
        val CACHE: MutableMap<Int, Any> = ResId::class.java.getDeclaredField("sCache")
            .apply { isAccessible = true }.get(null) as MutableMap<Int, Any>

        init {
            // Loads ResId, its static cache and the ResId::new lambda once, outside the model checker.
            check(ResId.of(ID_A).toInt() == ID_A)
            check(ResId.of(ID_B).toInt() == ID_B)
        }
    }
}
