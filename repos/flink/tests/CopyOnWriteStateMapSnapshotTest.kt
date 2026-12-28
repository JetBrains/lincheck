// Flink 2.3.1 (flink-runtime) — CopyOnWriteStateMap, the hash map behind every keyed state of the HashMap state
// backend: an asynchronous snapshot read by another thread while the task thread keeps modifying the map.
//
// The task thread takes a snapshot (snapshotMapArrays: it bumps the map version, registers it as the highest
// required snapshot version and copies the table; CopyOnWriteStateMap.java:476-535) and hands it to the snapshot
// thread, which walks the copied table and the entries' `next` chains while the task thread goes on: every later
// modification must copy an entry or a state object whose version is older than the snapshot instead of changing it
// in place (lines 268-445, 662-735). Contract: "snapshot integrity is protected through copy-on-write from the
// CopyOnWriteStateMap" (lines 752-756) and "the CopyOnWriteStateMap provides copy-on-write isolation for this
// snapshot" (CopyOnWriteStateMapSnapshot.java:46-48). The snapshot thread releases the snapshot when done
// (releaseSnapshot, lines 457-468, under the `snapshotVersions` monitor; the task thread reads
// `highestRequiredSnapshotVersion` without it).
//
// State: list states (ListSerializer over IntSerializer, whose copy() builds a new ArrayList); `append` is
// HeapListState.add: get() the list and add to it in place, put a new list if there is none. All keys have the
// same hash code, so all entries share one bucket chain and the chain copy-on-write paths run.
// Writer operations run in one thread (the task thread); `read` is the snapshot thread. The snapshot is handed over
// through an AtomicReference (production hands it over through the async snapshot executor).
// `read` walks the snapshot the way CopyOnWriteStateMapSnapshot.NonTransformSnapshotIterator does
// (`Arrays.stream(snapshotData).filter(Objects::nonNull)`, then each chain through `next`), as a plain loop so that the
// stream machinery stays out of the explored code, and releases the snapshot as the snapshot thread does.
// The sequential specification is an independent model (a TreeMap whose content is rendered at snapshot time):
// the default specification, the class itself run sequentially, would accept a copy-on-write error that also
// happens in one thread.
package org.apache.flink.runtime.state.heap

import org.apache.flink.api.common.typeutils.TypeSerializer
import org.apache.flink.api.common.typeutils.base.IntSerializer
import org.apache.flink.api.common.typeutils.base.ListSerializer
import org.apache.flink.runtime.state.VoidNamespace
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.ArrayList
import java.util.Collections
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicReference

/** A key whose hash code is the same for every id: all entries of the map land in one bucket. */
class CKey(val id: Int) {
    override fun equals(other: Any?): Boolean = other is CKey && other.id == id
    override fun hashCode(): Int = 7
    override fun toString(): String = id.toString()
}

private fun listOfOne(v: Int): MutableList<Int> {
    val l = ArrayList<Int>()
    l.add(v)
    return l
}

/** A snapshot handed to the snapshot thread: the copied table (entries of CopyOnWriteStateMap) and its version. */
class Snap(val data: Array<out Any?>, val version: Int)

@Param(name = "k", gen = IntGen::class, conf = "2:4")
@Param(name = "v", gen = IntGen::class, conf = "1:3")
class CopyOnWriteStateMapSnapshotTest {
    private val serializer: TypeSerializer<MutableList<Int>> = ListSerializer(IntSerializer.INSTANCE)
    private val map = CopyOnWriteStateMap<CKey, VoidNamespace, MutableList<Int>>(serializer)
    private val pending = AtomicReference<Snap?>(null)

    @Operation(nonParallelGroup = "writer")
    fun put(@Param(name = "k") k: Int, @Param(name = "v") v: Int) {
        map.put(CKey(k), VoidNamespace.INSTANCE, listOfOne(v))
    }

    @Operation(nonParallelGroup = "writer")
    fun append(@Param(name = "k") k: Int, @Param(name = "v") v: Int) {
        val list = map.get(CKey(k), VoidNamespace.INSTANCE)
        if (list == null) map.put(CKey(k), VoidNamespace.INSTANCE, listOfOne(v)) else list.add(v)
    }

    @Operation(nonParallelGroup = "writer")
    fun remove(@Param(name = "k") k: Int) {
        map.remove(CKey(k), VoidNamespace.INSTANCE)
    }

    /** Takes a snapshot and hands it to the snapshot thread, unless the previous one has not been read yet. */
    @Operation(nonParallelGroup = "writer")
    fun snapshot(): Boolean {
        if (pending.get() != null) return false
        val data = map.snapshotMapArrays()
        pending.set(Snap(data, map.getStateMapVersion()))
        return true
    }

    /** The snapshot thread: renders the handed-over snapshot ("none" if there is none) and releases it. */
    @Operation
    fun read(): String {
        val s = pending.getAndSet(null) ?: return "none"
        val parts = ArrayList<String>()
        for (head in s.data) {
            @Suppress("UNCHECKED_CAST")
            var e = head as CopyOnWriteStateMap.StateMapEntry<CKey, VoidNamespace, MutableList<Int>>?
            while (e != null) {
                parts.add("${e.key.id}=${e.state}")
                e = e.next
            }
        }
        map.releaseSnapshot(s.version)
        Collections.sort(parts)
        return parts.joinToStringPlain()
    }

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 500; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 3
            operationsBefore = 2
            operationsAfter = 1
            sequentialSpecification = CowMapSpec::class.java
            // Three entries in one chain; after the snapshot the task thread appends to the middle entry's list
            // in place (get() must copy it) and removes it (its predecessor must be copied).
            addCustomScenario {
                initial {
                    actor(CopyOnWriteStateMapSnapshotTest::put, 2, 1)
                    actor(CopyOnWriteStateMapSnapshotTest::put, 3, 1)
                    actor(CopyOnWriteStateMapSnapshotTest::put, 4, 1)
                }
                parallel {
                    thread {
                        actor(CopyOnWriteStateMapSnapshotTest::snapshot)
                        actor(CopyOnWriteStateMapSnapshotTest::append, 3, 2)
                        actor(CopyOnWriteStateMapSnapshotTest::remove, 3)
                    }
                    thread { actor(CopyOnWriteStateMapSnapshotTest::read) }
                }
                post { actor(CopyOnWriteStateMapSnapshotTest::read) }
            }
            // The snapshot is taken before the threads start; the reader races with in-place appends, a removal of
            // the chain's head and a new list for an existing key.
            addCustomScenario {
                initial {
                    actor(CopyOnWriteStateMapSnapshotTest::put, 2, 1)
                    actor(CopyOnWriteStateMapSnapshotTest::append, 3, 1)
                    actor(CopyOnWriteStateMapSnapshotTest::snapshot)
                }
                parallel {
                    thread {
                        actor(CopyOnWriteStateMapSnapshotTest::append, 2, 2)
                        actor(CopyOnWriteStateMapSnapshotTest::remove, 3)
                        actor(CopyOnWriteStateMapSnapshotTest::put, 2, 3)
                    }
                    thread { actor(CopyOnWriteStateMapSnapshotTest::read) }
                }
                post { actor(CopyOnWriteStateMapSnapshotTest::read) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

private fun List<String>.joinToStringPlain(): String {
    val sb = StringBuilder()
    var i = 0
    while (i < size) {
        if (i > 0) sb.append(',')
        sb.append(get(i))
        i++
    }
    return sb.toString()
}

/** The model: a map of lists; a snapshot is the map rendered when it is taken, handed over once. */
class CowMapSpec {
    private val m = TreeMap<Int, MutableList<Int>>()
    private var pending: String? = null

    fun put(k: Int, v: Int) {
        m.put(k, listOfOne(v))
    }

    fun append(k: Int, v: Int) {
        val l = m.get(k)
        if (l == null) m.put(k, listOfOne(v)) else l.add(v)
    }

    fun remove(k: Int) {
        m.remove(k)
    }

    fun snapshot(): Boolean {
        if (pending != null) return false
        val parts = ArrayList<String>()
        for (entry in m.entries) parts.add("${entry.key}=${entry.value}")
        pending = parts.joinToStringPlain()
        return true
    }

    fun read(): String {
        val p = pending ?: return "none"
        pending = null
        return p
    }
}
