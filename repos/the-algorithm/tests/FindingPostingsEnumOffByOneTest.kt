// twitter/the-algorithm @ c54bec0d — Earlybird realtime posting list (SkipListPostingList + SkipListPostingsEnum):
// a searcher sees half of a document that the indexing thread has not published yet.
//
// The single indexing thread appends a document's postings to the skip lists of its terms and then publishes a
// snapshot of the pool size, as EarlybirdRealtimeIndexSegmentWriter.addDocument does (updateSmallestDocID ->
// EarlybirdIndexSegmentData.buildIndexPointers -> SkipListPostingList.getMaxPublishedPointer = pool length) through
// the volatile `syncData`. A searcher takes the snapshot once and enumerates the postings with SkipListPostingsEnum,
// whose `maxPublishedPointer` "exists to prevent us from returning documents that are partially indexed".
// The field has no positions and no payloads (Earlybird's numeric fields, IndexOptions.DOCS), so the first posting
// of the next document is stored exactly at index == pool length, and `pointer <= maxPublishedPointer` lets it in.
package com.twitter.search.core.earlybird.index.inverted

import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPayloads
import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPositions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPostingsEnumOffByOneTest {
    private val postings = SkipListPostingList(HasPositions.NO, HasPayloads.NO, "from_user_id")
    private val terms = TermsArray(2, false)

    /** Models EarlybirdIndexSegmentData.syncData: the writer's volatile snapshot of the max published pointer. */
    @Volatile private var published = -1

    init {
        // Document 10 is indexed and published before the threads start. This is done in the constructor, not in
        // an initial part of the scenario: the first posting allocates the pool's first block of 16384 ints and
        // fills it with Arrays.fill, which the experimental checker would otherwise track write by write (the
        // first version of FindingPostingsEnumOffByOneTest did that; its jmm run timed out).
        index(10)
    }

    /** The indexing thread: one document with two terms of the same field, then publish. */
    @Operation(nonParallelGroup = "writer")
    fun index(doc: Int) {
        postings.appendPosting(0, terms, doc, SkipListContainer.INVALID_POSITION, null)
        postings.appendPosting(1, terms, doc, SkipListContainer.INVALID_POSITION, null)
        published = postings.getMaxPublishedPointer()
    }

    /** A searcher: one snapshot, the documents of both terms (e.g. a query `term0 AND term1`). */
    @Operation
    fun search(): List<List<Int>> {
        val snapshot = published
        val result = ArrayList<List<Int>>()
        result.add(searchTerm(postings, terms, 0, snapshot))
        result.add(searchTerm(postings, terms, 1, snapshot))
        return result
    }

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
                    thread { actor(FindingPostingsEnumOffByOneTest::index, 5) }
                    thread { actor(FindingPostingsEnumOffByOneTest::search) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
