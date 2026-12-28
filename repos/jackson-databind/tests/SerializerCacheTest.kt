// jackson-databind 2.23.0 — ser.SerializerCache: a shared LRUMap guarded by the cache's monitor, plus a read-only
// snapshot (ser.impl.ReadOnlyClassToSerializerMap) published through an AtomicReference and read without a lock.
// Adding a serializer for a new key invalidates the snapshot inside the same synchronized block; flush() clears both.
// Operations: typed and untyped adds, lookups in the shared map, lookups in the current read-only snapshot, flush.
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.ser.SerializerCache
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A serializer that only carries an id, so that lookups can return comparable results. */
class IdSerializer(@JvmField val id: Int) : JsonSerializer<Any>() {
    override fun serialize(value: Any?, gen: JsonGenerator?, serializers: SerializerProvider?) {}
}

@Param(name = "type", gen = IntGen::class, conf = "0:1")
@Param(name = "ser", gen = IntGen::class, conf = "1:2")
class SerializerCacheTest {
    // maxCached 8: initial capacity 2, so the backing ConcurrentHashMap has 8 slots and the snapshot build iterates
    // only 8 of them (a 64-slot table trips the checkers' loop detector); at most 4 entries are added, none is evicted.
    private val cache = SerializerCache(8)
    private val ser1 = IdSerializer(1)
    private val ser2 = IdSerializer(2)

    // Class literals, not a static array: the checker must not read static state created outside the scenario.
    private fun cls(t: Int): Class<*> = if (t == 0) java.util.ArrayList::class.java else java.util.HashMap::class.java
    private fun ser(s: Int): JsonSerializer<Any> = if (s == 1) ser1 else ser2
    private fun id(s: JsonSerializer<Any>?): Int? = (s as IdSerializer?)?.id

    @Operation fun addTyped(@Param(name = "type") t: Int, @Param(name = "ser") s: Int) =
        cache.addTypedSerializer(cls(t), ser(s))
    @Operation fun addUntyped(@Param(name = "type") t: Int, @Param(name = "ser") s: Int) =
        cache.addAndResolveNonTypedSerializer(cls(t), ser(s), null)
    @Operation fun sharedTyped(@Param(name = "type") t: Int): Int? = id(cache.typedValueSerializer(cls(t)))
    @Operation fun sharedUntyped(@Param(name = "type") t: Int): Int? = id(cache.untypedValueSerializer(cls(t)))
    @Operation fun readOnlyTyped(@Param(name = "type") t: Int): Int? =
        id(cache.getReadOnlyLookupMap().typedValueSerializer(cls(t)))
    @Operation fun readOnlyUntyped(@Param(name = "type") t: Int): Int? =
        id(cache.getReadOnlyLookupMap().untypedValueSerializer(cls(t)))
    @Operation fun flush() = cache.flush()

    // Custom scenarios (random ones are too slow under sc/jmm on this lock- and CHM-heavy code).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // A snapshot exists; a writer adds a new key and invalidates it while a reader looks the key up
            // in the snapshot and in the shared map.
            addCustomScenario {
                initial {
                    actor(SerializerCacheTest::addTyped, 0, 1)
                    actor(SerializerCacheTest::readOnlyTyped, 0)
                }
                parallel {
                    thread { actor(SerializerCacheTest::addTyped, 1, 2) }
                    thread { actor(SerializerCacheTest::readOnlyTyped, 1); actor(SerializerCacheTest::sharedTyped, 1) }
                }
                post { actor(SerializerCacheTest::readOnlyTyped, 1) }
            }
            // flush() races with a reader that takes (and possibly rebuilds) the snapshot.
            addCustomScenario {
                initial { actor(SerializerCacheTest::addUntyped, 0, 1) }
                parallel {
                    thread { actor(SerializerCacheTest::flush) }
                    thread { actor(SerializerCacheTest::readOnlyUntyped, 0); actor(SerializerCacheTest::sharedUntyped, 0) }
                }
                post { actor(SerializerCacheTest::readOnlyUntyped, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Cache the class names (Class.name is filled lazily by a native method) and their String hash codes
        // before any scenario runs.
        init {
            java.util.ArrayList::class.java.name.hashCode()
            java.util.HashMap::class.java.name.hashCode()
        }
    }
}
