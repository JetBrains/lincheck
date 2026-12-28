// scala-library 2.13.18 — scala.collection.concurrent.TrieMap, checked for linearizability
// under sequential consistency and under the relaxed Java memory model.
//
// Contract (TrieMap Scaladoc, TrieMap.scala:678-686): "A concurrent hash-trie or TrieMap is a concurrent
// thread-safe lock-free implementation of a hash array mapped trie. [...] It supports O(1), atomic, lock-free
// snapshots which are used to implement linearizable lock-free size, iterator and clear operations."
// readOnlySnapshot (TrieMap.scala:862-863): "Returns a read-only snapshot of this TrieMap.
// This operation is lock-free and linearizable."
//
// Every field shared between threads is volatile (INodeBase.mainnode, MainNode.prev, CNodeBase.csize,
// TrieMap.root, RDCSS_Descriptor.committed) or final, so this is a plain-interleaving check of the
// GCAS / RDCSS machinery: tomb nodes and their clean-up, generation renewal after a snapshot, root replacement.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import scala.collection.concurrent.TrieMap

/**
 * All keys share the five lowest hash bits and differ in the next five: two keys collide in the root node
 * and live in a second-level node, whose contraction on removal goes through a tomb node (TNode).
 */
class CollidingAtRootHashing : scala.util.hashing.Hashing<Int> {
    override fun hash(x: Int): Int = x shl 5
}

@Param(name = "key", gen = IntGen::class, conf = "1:2")
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class TrieMapTest {
    private val map = TrieMap<Int, Int>(CollidingAtRootHashing(), scala.math.Equiv.universal<Int>())

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v).toNullable()
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k).toNullable()
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k).toNullable()
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? =
        map.putIfAbsent(k, v).toNullable()
    @Operation fun size(): Int = map.size()
    @Operation fun clear() { map.clear() }

    /**
     * Both keys read from one read-only snapshot, encoded as 10 * value(1) + value(2), 0 for an absent key.
     * The snapshot is itself a TrieMap (`new TrieMap(r, null, hashing, equality)`, TrieMap.scala:877);
     * the cast only spares the Kotlin compiler the inherited generic signatures of scala.collection.Map.
     */
    @Operation fun snapshot(): Int {
        val view = map.readOnlySnapshot() as TrieMap<Int, Int>
        return 10 * (view.get(1).toNullable() ?: 0) + (view.get(2).toNullable() ?: 0)
    }

    private fun base() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    private fun parts() = listOf(
        // A snapshot taken while one key is added and the other removed sees {1}, {1, 2} or {2}, never {}.
        HuntPart("snapshot-vs-updates", 150_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial { actor(TrieMapTest::put, 1, 1) }
                        parallel {
                            thread { actor(TrieMapTest::put, 2, 2); actor(TrieMapTest::remove, 1) }
                            thread { actor(TrieMapTest::snapshot) }
                        }
                        post { actor(TrieMapTest::snapshot) }
                    }
                }
            }
        },
        // A removal that tombs the second-level node races with an insertion into and a lookup through that node.
        HuntPart("tomb-vs-insert", 150_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial { actor(TrieMapTest::put, 1, 1); actor(TrieMapTest::put, 2, 2) }
                        parallel {
                            thread { actor(TrieMapTest::remove, 1) }
                            thread { actor(TrieMapTest::put, 1, 3); actor(TrieMapTest::get, 2) }
                        }
                        post { actor(TrieMapTest::size); actor(TrieMapTest::snapshot) }
                    }
                }
            }
        },
        // clear() replaces the root (RDCSS) while another thread inserts.
        HuntPart("clear-vs-put", 150_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial { actor(TrieMapTest::put, 1, 1) }
                        parallel {
                            thread { actor(TrieMapTest::clear); actor(TrieMapTest::get, 2) }
                            thread { actor(TrieMapTest::put, 2, 2); actor(TrieMapTest::size) }
                        }
                        post { actor(TrieMapTest::snapshot) }
                    }
                }
            }
        },
        // size() starts a new generation; updates that began in the old one must abort (FailedNode) and retry.
        HuntPart("size-vs-updates", 150_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        initial { actor(TrieMapTest::put, 1, 1); actor(TrieMapTest::put, 2, 2) }
                        parallel {
                            thread { actor(TrieMapTest::size); actor(TrieMapTest::put, 1, 2) }
                            thread { actor(TrieMapTest::remove, 2); actor(TrieMapTest::size) }
                        }
                        post { actor(TrieMapTest::snapshot) }
                    }
                }
            }
        },
        HuntPart("putIfAbsent-vs-remove", 150_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(TrieMapTest::putIfAbsent, 1, 1); actor(TrieMapTest::remove, 1) }
                            thread { actor(TrieMapTest::putIfAbsent, 1, 2); actor(TrieMapTest::get, 1) }
                        }
                        post { actor(TrieMapTest::snapshot) }
                    }
                }
            }
        },
        HuntPart("random-4x500", 80_000) { base().apply {
            scenarioGeneration {
                randomScenarios = 4
            }
        } },
    )

    @Test fun classic() = runHuntParts(parts()) { Lincheck.runConcurrentTest(it, this::class.java) }
    @Test fun sc() = runHuntParts(parts()) { it.model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() = runHuntParts(parts()) { it.model(Model.JMM).checkOrFail(this::class.java) }

    companion object { init { ScalaWarmUp.ensure() } }
}
