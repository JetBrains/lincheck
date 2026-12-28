// spring-core 7.0.10 — ConcurrentReferenceHashMap: get() of a key nobody touches, while another thread
// removes a different key and thereby purges the segment.
//
// The purge rebuilds every chain of the segment from *new* Reference objects and stores them into the
// plain slots of the reference array; get() reads those slots without the lock. Whether a reader that
// races on a slot sees the referent of the new Reference depends on a field the checker cannot see:
// `java.lang.ref.Reference.referent` (java.lang.ref is not instrumented). This test therefore plugs in a
// ReferenceManager — the documented extension point, "can be overridden if alternative reference types
// need to be supported" — whose references have the field layout of java.lang.ref.Reference in JDK 17
// and are visible to the checker. The map itself is the unmodified library class.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.util.ConcurrentReferenceHashMap

class ModelledReferenceMap<K : Any, V : Any>(initialCapacity: Int, loadFactor: Float, concurrencyLevel: Int) :
    ConcurrentReferenceHashMap<K, V>(initialCapacity, loadFactor, concurrencyLevel) {

    override fun createReferenceManager(): ReferenceManager = ModelledManager()

    private inner class ModelledManager : ReferenceManager() {
        private val queue = ModelledQueue<K, V>()

        override fun createReference(
            entry: ConcurrentReferenceHashMap.Entry<K, V>, hash: Int, next: ConcurrentReferenceHashMap.Reference<K, V>?
        ): ConcurrentReferenceHashMap.Reference<K, V> = ModelledReference(entry, hash, next, queue)

        override fun pollForPurge(): ConcurrentReferenceHashMap.Reference<K, V>? = queue.poll()
    }

    /**
     * Mirrors SoftEntryReference extends java.lang.ref.SoftReference:
     * `hash` and `nextReference` are final (SoftEntryReference), `referent` is a plain non-final field
     * assigned by the constructor (`private T referent;` in java.lang.ref.Reference), `release()` is
     * `Reference.enqueue()`: clear the referent, then enqueue.
     */
    private class ModelledReference<K : Any, V : Any>(
        entry: ConcurrentReferenceHashMap.Entry<K, V>,
        private val hash: Int,
        private val nextReference: ConcurrentReferenceHashMap.Reference<K, V>?,
        private val queue: ModelledQueue<K, V>,
    ) : ConcurrentReferenceHashMap.Reference<K, V> {
        private var referent: ConcurrentReferenceHashMap.Entry<K, V>? = entry
        @Volatile @JvmField var enqueued = false
        @Volatile @JvmField var nextInQueue: ModelledReference<K, V>? = null

        override fun get(): ConcurrentReferenceHashMap.Entry<K, V>? = referent
        override fun getHash(): Int = hash
        override fun getNext(): ConcurrentReferenceHashMap.Reference<K, V>? = nextReference
        override fun release() { referent = null; queue.enqueue(this) }
    }

    /** Mirrors java.lang.ref.ReferenceQueue of JDK 17: a lock-protected list with a volatile head. */
    private class ModelledQueue<K : Any, V : Any> {
        private val lock = Any()
        @Volatile private var head: ModelledReference<K, V>? = null

        fun enqueue(r: ModelledReference<K, V>): Boolean = synchronized(lock) {
            if (r.enqueued) return false
            r.nextInQueue = head ?: r
            head = r
            r.enqueued = true
            true
        }

        fun poll(): ModelledReference<K, V>? {
            if (head == null) return null
            synchronized(lock) {
                val r = head ?: return null
                val rn = r.nextInQueue
                head = if (rn === r) null else rn
                r.nextInQueue = r
                return r
            }
        }
    }
}

class FindingReferenceMapPublicationTest {
    // one segment, as in ConcurrentReferenceHashMapTest
    private val map = ModelledReferenceMap<Int, Int>(2, 0.75f, 1)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun remove(k: Int): Int? = map.remove(k)

    // Key 1 is in the map before, during and after the parallel part: get(1) has to return 1.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingReferenceMapPublicationTest::put, 1, 1); actor(FindingReferenceMapPublicationTest::put, 2, 2) }
                parallel {
                    thread { actor(FindingReferenceMapPublicationTest::remove, 2) }
                    thread { actor(FindingReferenceMapPublicationTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
