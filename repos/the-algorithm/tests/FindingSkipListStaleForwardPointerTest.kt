// twitter/the-algorithm @ c54bec0d — Earlybird realtime posting list (SkipListContainer + SkipListPostingsEnum):
// a searcher follows the link to a posting the indexing thread is still adding and reads the posting's forward
// pointer before it is visible, so it gets the pool's fill value INITIAL_VALUE (-2) as a pointer.
//
// SkipListContainer.insert writes the new node into the IntBlockPool with plain stores, writes the volatile
// `maxPoolPointer` (sync), and only then links the node in with plain stores. A reader follows links without any
// acquire; when it reads INITIAL_VALUE it re-reads the slot after a volatile read of `maxPoolPointer`, which does not
// help when that read returns the value from before the insert. SkipListPostingsEnum follows links to unpublished
// postings by design ("These pointers are safe to follow, but the documents should not be returned"), and
// TermsArray.getPostingsPointer promises the pointer "is guaranteed to be memory safe to follow to its target".
// The field has positions (text fields), so the new posting lies beyond the published snapshot and is skipped,
// unlike in FindingPostingsEnumOffByOneTest.
package com.twitter.search.core.earlybird.index.inverted

import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPayloads
import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPositions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSkipListStaleForwardPointerTest {
    private val postings = SkipListPostingList(HasPositions.YES, HasPayloads.NO, "text")
    private val terms = TermsArray(1, false)

    /** Models EarlybirdIndexSegmentData.syncData: the writer's volatile snapshot of the max published pointer. */
    @Volatile private var published = -1

    init {
        // Document 10 is indexed and published before the threads start. This is done in the constructor, not in
        // an initial part of the scenario: the first posting allocates the pool's first block of 16384 ints and
        // fills it with Arrays.fill, which the experimental checker would otherwise track write by write (the
        // first version of FindingPostingsEnumOffByOneTest did that; its jmm run timed out).
        index(10)
    }

    /** The indexing thread: append a posting of the term (position 0), then publish. */
    @Operation(nonParallelGroup = "writer")
    fun index(doc: Int) {
        postings.appendPosting(0, terms, doc, 0, null)
        published = postings.getMaxPublishedPointer()
    }

    /** A searcher: take the snapshot and enumerate the documents of the term. */
    @Operation
    fun search(): List<Int> = searchTerm(postings, terms, 0, published)

    private fun options() = LincheckSettings {
        modelChecking {
            // SkipListContainer loops over its 10 tower levels: keep the classic checker from forcing
            // thread switches inside them (defect L24 b).
            loopDetection { loopBound = 100; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSkipListStaleForwardPointerTest::index, 5) }
                    thread { actor(FindingSkipListStaleForwardPointerTest::search) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
