// Lucene 10.6.1 — IndexReader refcounting and the "closed by child" flag.
// Closing a child reader sets the parent's plain field `closedByChild` and then performs a
// "fake write" `parent.refCount.addAndGet(0)` (IndexReader.java:179-181); the parent's
// ensureOpen() reads refCount (volatile) before closedByChild (IndexReader.java:270-279) and relies on
// that volatile read to see the flag. The parent is a MultiReader over a leafless MultiReader child.
import org.apache.lucene.index.MultiReader
import org.apache.lucene.store.AlreadyClosedException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class IndexReaderClosedByChildTest {
    private val child = MultiReader()
    private val parent = MultiReader(child) // registers itself as a parent of child

    @Operation fun closeChild() = child.close()
    @Operation fun parentTryIncRef(): Boolean = parent.tryIncRef()
    @Operation fun parentRefCount(): Int = parent.refCount

    // storedFields() runs the parent's ensureOpen() and does not touch the child (BaseCompositeReader.java:171-173).
    // (A first version used getDocCount, which also asks the child and so sees the child's own refCount: wrong test.)
    @Operation fun useParent(): String = try {
        parent.storedFields()
        "open"
    } catch (e: AlreadyClosedException) {
        if (e.message == "this IndexReader is closed") "closed" else "closedByChild"
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Random scenarios are left out: two useParent() calls in one thread against closeChild() can read
            // closedByChild "new then old" (plain read-read incoherence), a shape no hardware shows.
            randomScenarios = 0
            invocationsPerScenario = 10_000
            // T2 reads refCount 2, which T1 writes only after closeChild() returned; a sequential order then puts
            // closeChild() before useParent(), so useParent() must report closedByChild.
            addCustomScenario {
                parallel {
                    thread {
                        actor(IndexReaderClosedByChildTest::closeChild)
                        actor(IndexReaderClosedByChildTest::parentTryIncRef)
                    }
                    thread {
                        actor(IndexReaderClosedByChildTest::parentRefCount)
                        actor(IndexReaderClosedByChildTest::useParent)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Run the class initialisers (IndexWriter, WeakHashMap, ...) before Lincheck starts.
        init { MultiReader(MultiReader()).close() }
    }
}
