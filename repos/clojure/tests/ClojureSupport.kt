// Clojure 1.12.6 — shared support for the clojure.lang tests.
import clojure.lang.AFn
import clojure.lang.Cons
import clojure.lang.IChunkedSeq
import clojure.lang.ISeq
import clojure.lang.LazySeq
import clojure.lang.Range

/** Number of elements of [newRange]. */
const val RANGE_SIZE = 33

/**
 * `(range 0.0 33.0)`. A non-integer argument makes `clojure.core/range` build a `clojure.lang.Range`
 * (integer arguments give the immutable `LongRange`). 33 elements are one full chunk of 32 plus a chunk of one.
 */
fun newRange(): ISeq = Range.create(0.0, 33.0)

/** Counts the elements chunk by chunk, the way `map`, `filter`, `keep`, `doseq` and `for` walk a chunked seq. */
fun rangeChunkedCount(seq: ISeq?): Int {
    var s = seq
    var n = 0
    while (s != null) {
        val chunked = s as IChunkedSeq
        n += chunked.chunkedFirst().count()   // (count (chunk-first s))
        s = chunked.chunkedNext()             // (chunk-next s)
    }
    return n
}

/** Counts the elements after one `next` step, the way `rest`, `nth`, `count` and `last` start: 1 + the rest. */
fun rangeCountAfterNext(seq: ISeq): Int = 1 + rangeChunkedCount(seq.next())

/**
 * Body of a lazy seq: returns a one-element seq holding the number of times the body has run.
 * `lazy-seq` promises to "invoke the body only the first time seq is called", so that element must be 1.
 */
class CountingBody : AFn() {
    private var runs = 0

    override fun invoke(): Any? {
        runs++
        return Cons(runs, null)
    }
}

/** Body of a lazy seq that returns another lazy seq, as `(lazy-seq (lazy-seq ...))`, `concat` and `lazy-cat` do. */
class DelegatingBody(private val inner: LazySeq) : AFn() {
    override fun invoke(): Any? = inner
}

/** `(first (seq lazy))`, or null when `seq` reports the lazy seq as empty. */
fun firstOf(lazy: LazySeq): Int? = lazy.seq()?.first() as Int?

/**
 * Loads the Clojure runtime and runs every operation of the tests once, on the JUnit thread, before the
 * model checker installs its instrumentation: `Range` needs `clojure.lang.Numbers` and `LazySeq` needs
 * `clojure.lang.RT`, and initialising either loads all of `clojure.core`.
 */
object ClojureWarmUp {
    init {
        val start = System.nanoTime()
        Class.forName("clojure.lang.RT")
        check(rangeChunkedCount(newRange()) == RANGE_SIZE)
        check(rangeCountAfterNext(newRange()) == RANGE_SIZE)
        val inner = LazySeq(CountingBody())
        val outer = LazySeq(DelegatingBody(inner))
        check(firstOf(outer) == 1 && firstOf(inner) == 1 && inner.first() == 1)
        check(inner.isRealized() && outer.isRealized())
        println("CLOJURE_WARMUP millis=${(System.nanoTime() - start) / 1_000_000}")
    }

    fun touch() {}
}
