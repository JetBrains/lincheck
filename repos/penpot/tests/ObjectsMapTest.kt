// penpot/penpot @31c139b4 — app.common.types.objects-map/ObjectsMap, the JVM implementation
// (common/src/app/common/types/objects_map.cljc:338-459): the map of shapes of a page. Lookups decode lazily and
// memoize into `cache`; `valAt` reads `cache` without the lock and takes `(locking this ...)` only on a miss,
// where it replaces `cache` (objects_map.cljc:422-432). `cache` is declared without `^:unsynchronized-mutable`,
// i.e. as a final field, and is assigned after construction with `(set! (.-cache this) ...)`; `data`, `modified`
// and `hash` are plain mutable fields. The `locking` in `valAt` and `compact` is the evidence that instances are
// meant to be shared by threads.
//
// The map holds KEY_PRESENT (assoc'ed, so it lives in `cache`); KEY_ABSENT is not in it, so looking it up takes
// the locked path and memoizes `nil` into a new `cache`, which the other thread reads without the lock.
// Not covered: `compact`/`get-data` and lookups of stored (encoded) entries, which run transit and Jackson
// (thread-local buffer recyclers held through soft references) inside the analysed code.
import clojure.lang.IHashEq
import clojure.lang.IPersistentMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ObjectsMapTest {
    companion object { init { Penpot.touch() } }

    private val map: IPersistentMap = Penpot.newObjectsMap()

    @Operation fun getPresent(): Any? = map.valAt(Penpot.KEY_PRESENT)
    @Operation fun getAbsent(): Any? = map.valAt(Penpot.KEY_ABSENT)
    @Operation fun containsAbsent(): Boolean = map.containsKey(Penpot.KEY_ABSENT)
    @Operation fun count(): Int = map.count()
    @Operation fun hash(): Int = (map as IHashEq).hasheq()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            // The locked miss path against the unlocked hit path, both ways round.
            addCustomScenario {
                parallel {
                    thread { actor(ObjectsMapTest::getAbsent); actor(ObjectsMapTest::getPresent) }
                    thread { actor(ObjectsMapTest::getPresent); actor(ObjectsMapTest::getAbsent) }
                }
                post { actor(ObjectsMapTest::count); actor(ObjectsMapTest::getPresent) }
            }
            // A miss that replaces `cache` while the other thread hashes the map through it.
            addCustomScenario {
                parallel {
                    thread { actor(ObjectsMapTest::getAbsent) }
                    thread { actor(ObjectsMapTest::hash); actor(ObjectsMapTest::containsAbsent) }
                }
                post { actor(ObjectsMapTest::hash) }
            }
            // The hash cache: `hasheq` is `(when-not hash (set! hash (Murmur3/hashUnordered this))) hash`
            // (lines 378-382), two plain reads of `hash`. A thread that sees the other's value in the first read
            // may, by the letter of the JMM, read the initial nil in the second and fail to unbox it to an int.
            // The same code is in app.util.objects-map (objects_map.clj:91-95), PathData (path/impl.cljc:338-341)
            // and Fills (fills/impl.cljc:289-293).
            addCustomScenario {
                parallel {
                    thread { actor(ObjectsMapTest::hash) }
                    thread { actor(ObjectsMapTest::hash) }
                }
                post { actor(ObjectsMapTest::hash) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
