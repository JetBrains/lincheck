// Lucene 10.6.1 — org.apache.lucene.search.ReferenceManager (the base of SearcherManager and ReaderManager):
// acquire()/release() against maybeRefreshBlocking() and close(), managing real IndexReaders
// (leafless MultiReaders), whose tryIncRef/decRef do the reference counting.
import org.apache.lucene.index.MultiReader
import org.apache.lucene.search.ReferenceManager
import org.apache.lucene.store.AlreadyClosedException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A reader without leaves that remembers which refresh produced it. */
class GenReader(val gen: Int) : MultiReader()

/** Manages GenReaders the way ReaderManager manages DirectoryReaders: every refresh opens a new reader. */
class GenReaderManager(initial: GenReader) : ReferenceManager<GenReader>() {
    /** Every reader this manager has held; appended under the refresh lock. */
    val created = ArrayList<GenReader>()

    init {
        current = initial
        created.add(initial)
    }

    override fun decRef(reference: GenReader) {
        reference.decRef()
    }

    override fun refreshIfNeeded(referenceToRefresh: GenReader): GenReader {
        val next = GenReader(referenceToRefresh.gen + 1)
        created.add(next)
        return next
    }

    override fun tryIncRef(reference: GenReader): Boolean = reference.tryIncRef()
    override fun getRefCount(reference: GenReader): Int = reference.refCount
    fun currentReference(): GenReader? = current
}

class ReferenceManagerTest {
    private val mgr = GenReaderManager(GenReader(0))

    /**
     * Acquires the current reader, uses it and releases it.
     * Returns its generation, -1 if the acquired reader was closed while held, -2 if the manager was closed.
     */
    @Operation fun search(): Int {
        val r = try { mgr.acquire() } catch (e: AlreadyClosedException) { return -2 }
        var result = r.gen
        try { r.getDocCount("f") } catch (e: AlreadyClosedException) { result = -1 }
        try { mgr.release(r) } catch (e: IllegalStateException) { result = -1 }
        return result
    }

    /** false: the manager was closed. */
    @Operation fun refresh(): Boolean = try {
        mgr.maybeRefreshBlocking()
        true
    } catch (e: AlreadyClosedException) {
        false
    }

    @Operation fun close() = mgr.close()

    /** At the end only the current reader is open, with the manager's single reference. */
    @Validate fun refCounts() {
        val cur = mgr.currentReference()
        for (r in mgr.created) {
            val expected = if (r === cur) 1 else 0
            check(r.refCount == expected) { "reader of generation ${r.gen} has refCount ${r.refCount}, expected $expected" }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 2
            invocationsPerScenario = 200
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Searches race with the swap and release of the reader they acquired.
            // The post part is needed: without one, the experimental checker runs the validation function
            // without a join edge to the other thread, so it reads stale refCounts (first version of this test).
            addCustomScenario {
                parallel {
                    thread {
                        actor(ReferenceManagerTest::search)
                        actor(ReferenceManagerTest::search)
                    }
                    thread {
                        actor(ReferenceManagerTest::refresh)
                        actor(ReferenceManagerTest::close)
                    }
                }
                post { actor(ReferenceManagerTest::search) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Run the class initialisers before Lincheck starts.
        init {
            val m = GenReaderManager(GenReader(0))
            m.release(m.acquire())
            m.maybeRefreshBlocking()
            m.close()
        }
    }
}
