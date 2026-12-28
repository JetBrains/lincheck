// Jenkins core 2.594 — hudson.util.KeyedDataStorage, the single-flight loading cache behind FingerprintMap.
// Class Javadoc (KeyedDataStorage.java:49-52): "care has to be taken to ensure that there's only one data object in
// memory for any given key. That means load and create operation needs to be synchronized. This class implements
// this logic"; load() (lines 191-194): "KeyedDataStorage class serializes the requests so that no two threads call
// the load(String) method with the same parameter concurrently. This ensures that there's only up to one data object
// for any key."
// The storage under test keeps its "disk" in a map: load() returns a fresh object for a key that is on disk, create()
// writes the key to disk, as FingerprintMap.create does (the Fingerprint constructor calls save()).
// Every object gets a new id, so two objects for one key show up as two different ids.
import hudson.util.KeyedDataStorage
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A data object; [id] tells apart the objects made by different load() and create() calls. */
class StoredRecord(val id: Int)

/** A [KeyedDataStorage] over a fake disk: a key is on disk once create() has run for it. */
class FakeDiskStorage : KeyedDataStorage<StoredRecord, String>() {
    private val disk = ConcurrentHashMap<String, Boolean>()
    private val objects = AtomicInteger()

    override fun load(key: String): StoredRecord? =
        if (disk.containsKey(key)) StoredRecord(objects.incrementAndGet()) else null

    override fun create(key: String, createParams: String): StoredRecord {
        disk[key] = true
        return StoredRecord(objects.incrementAndGet())
    }
}

/** Keys as string constants (no string building inside operations). */
fun storageKey(k: Int): String = if (k == 2) "md5-2" else "md5-3"

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class KeyedDataStorageTest {
    private val storage = FakeDiskStorage()

    /** The id of the object held for the key, or null if there is none (FingerprintMap.get). */
    @Operation fun get(@Param(name = "key") k: Int): Int? = storage.get(storageKey(k))?.id

    /** The id of the object held for the key, created if there is none (FingerprintMap.getOrCreate). */
    @Operation fun getOrCreate(@Param(name = "key") k: Int): Int = storage.getOrCreate(storageKey(k), "params").id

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

    companion object {
        // Loads KeyedDataStorage and its helpers once, outside the model checker.
        init {
            val t = KeyedDataStorageTest()
            check(t.get(2) == null && t.getOrCreate(2) == 1 && t.get(2) == 1 && t.getOrCreate(3) == 2)
        }
    }
}
