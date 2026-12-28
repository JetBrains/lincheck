// Jenkins core 2.594 — hudson.util.KeyedDataStorage: a get() that finds nothing removes the entry that a concurrent
// getOrCreate() has just installed, so the next get() loads a second data object for the same key.
// Suspected race (KeyedDataStorage.java:152-180): get() puts its Loading placeholder, load() returns null, it
// publishes null through the placeholder (line 173) and only then removes the key unconditionally (line 180).
// A getOrCreate() that saw the null replaces the placeholder (line 153), creates the object and caches it
// (line 178) in between; the unconditional remove then drops that cached object.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingKeyedDataStorageDuplicateTest {
    private val storage = FakeDiskStorage()

    @Operation fun get(k: Int): Int? = storage.get(storageKey(k))?.id
    @Operation fun getOrCreate(k: Int): Int = storage.getOrCreate(storageKey(k), "params").id

    // An empty storage; get(2) races with getOrCreate(2), then get(2) runs alone.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingKeyedDataStorageDuplicateTest::get, 2) }
                    thread { actor(FindingKeyedDataStorageDuplicateTest::getOrCreate, 2) }
                }
                post { actor(FindingKeyedDataStorageDuplicateTest::get, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = FindingKeyedDataStorageDuplicateTest()
            check(t.get(2) == null && t.getOrCreate(2) == 1 && t.get(2) == 1)
        }
    }
}
