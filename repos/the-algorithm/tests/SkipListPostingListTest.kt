// twitter/the-algorithm @ c54bec0d — Earlybird realtime posting list (SkipListPostingList over SkipListContainer,
// read through SkipListPostingsEnum), random scenarios.
// SkipListContainer: "This implementation is lock free and thread safe with ONE writer thread and MULTIPLE reader
// threads." The writer appends a document with two terms and publishes the pool size through a volatile field
// (EarlybirdIndexSegmentData.syncData); a searcher enumerates both terms under one snapshot. A text field (with
// positions) is used, so the off-by-one of FindingPostingsEnumOffByOneTest does not apply.
package com.twitter.search.core.earlybird.index.inverted

import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPayloads
import com.twitter.search.core.earlybird.index.inverted.SkipListContainer.HasPositions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "doc", gen = IntGen::class, conf = "2:6")
class SkipListPostingListTest {
    private val postings = SkipListPostingList(HasPositions.YES, HasPayloads.NO, "text")
    private val terms = TermsArray(2, false)
    @Volatile private var published = -1

    init {
        // Document 1 (outside the generated range) is indexed before the threads start, in the constructor: the
        // first posting allocates and fills (Arrays.fill) the pool's first block of 16384 ints, which the
        // experimental checker would otherwise track write by write.
        index(1)
    }

    @Operation(nonParallelGroup = "writer")
    fun index(@Param(name = "doc") doc: Int) {
        postings.appendPosting(0, terms, doc, 0, null)
        postings.appendPosting(1, terms, doc, 0, null)
        published = postings.getMaxPublishedPointer()
    }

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
            loopDetection { loopBound = 100; loopIterationsBeforeThreadSwitch = 100 }
        }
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
