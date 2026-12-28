// apolloconfig/apollo @ 8e025b1d — CaseInsensitiveMultimapWrapper (apollo-configservice), the registry of pending
// long-poll requests in NotificationControllerV2 (NotificationControllerV2.java:73-74): watched key -> set of
// DeferredResultWrappers, keys compared case-insensitively. put() adds inside ConcurrentHashMap.compute, remove()
// removes inside computeIfPresent and drops an emptied set (CaseInsensitiveMultimapWrapper.java:56-75);
// get() returns an unmodifiable view of the live set, containsKey() checks it is non-empty (lines 77-85).
// Class Javadoc (lines 32-34): "This class is thread-safe if and only if the supplied delegate map and the sets
// produced by setSupplier are thread-safe." Built exactly as the controller builds it:
// Maps.newConcurrentMap() and Sets::newConcurrentHashSet. size() is documented as best-effort and left out.
import com.ctrip.framework.apollo.configservice.wrapper.CaseInsensitiveMultimapWrapper
import com.google.common.collect.Maps
import com.google.common.collect.Sets
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Supplier

/** Watched keys of one namespace in two spellings, and one other key. */
fun watchedKey(k: Int): String = when (k) {
    0 -> "app+default+application"
    1 -> "APP+default+Application"
    else -> "app+default+other"
}

@Param(name = "key", gen = IntGen::class, conf = "0:2")
@Param(name = "value", gen = IntGen::class, conf = "2:3")
class CaseInsensitiveMultimapWrapperTest {
    private val results = CaseInsensitiveMultimapWrapper<Int>(
        Maps.newConcurrentMap(), Supplier { Sets.newConcurrentHashSet<Int>() })

    /** A long-poll request registers for a key (pollNotification). */
    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = results.put(watchedKey(k), v)

    /** A completed request unregisters (the onCompletion callback). */
    @Operation fun remove(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Boolean = results.remove(watchedKey(k), v)

    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = results.containsKey(watchedKey(k))

    /** handleMessage copies the registered requests of the key; rendered sorted. */
    @Operation fun get(@Param(name = "key") k: Int): String {
        val sorted = java.util.TreeSet<Int>()
        for (v in results.get(watchedKey(k))) sorted.add(v)
        return sorted.toString()
    }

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
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
