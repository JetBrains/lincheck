// twitter/the-algorithm @ c54bec0d — shared helpers of the Earlybird realtime posting list tests.
// The tests live in the library's package because TermsArray's constructor is package-private.
package com.twitter.search.core.earlybird.index.inverted

import org.apache.lucene.search.DocIdSetIterator

/**
 * The searcher side of Earlybird's realtime index, as EarlybirdRealtimeIndexSegmentAtomicReader and
 * RealtimeIndexTerms do it: the caller has read the writer's published snapshot of the pool size
 * (EarlybirdIndexSegmentData.syncData, a volatile field) and enumerates the posting list of [term] with
 * SkipListPostingsEnum, which skips the postings beyond that snapshot.
 */
internal fun searchTerm(postings: SkipListPostingList, terms: TermsArray, term: Int, maxPublishedPointer: Int): ArrayList<Int> {
    val docs = ArrayList<Int>()
    val pointer = terms.getPostingsPointer(term)
    if (pointer == TermsArray.INVALID) return docs
    val e = postings.postings(pointer, terms.getDocumentFrequency()[term], maxPublishedPointer)
    var d = e.nextDoc()
    while (d != DocIdSetIterator.NO_MORE_DOCS) {
        docs.add(d)
        d = e.nextDoc()
    }
    return docs
}
