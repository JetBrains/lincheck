# FasterXML/jackson-core — com.fasterxml.jackson.core:jackson-core:2.23.0

## Scope
jackson-core has a small concurrency surface.
Parsers, generators, `TextBuffer` and the other per-stream objects are single-threaded by contract.
What threads share is the `JsonFactory` ("Factory instances are thread-safe and reusable after configuration (if any)",
`JsonFactory.java:33-34`) and, through it, the symbol tables' roots and the buffer-recycler pools.
JDK 17; the 2.23.0 class files load on it.
I tested four structures (eight `hunt-*` calls in total):

- `RecyclerPool.LockFreePoolBase`, the pool behind `JsonRecyclerPools.LockFreePool` (deprecated since 2.18, still shipped).
  It is a Treiber stack: an `AtomicReference` head and nodes with a **plain** `next` field (`RecyclerPool.java:386-393`).
  The popper clears `next` with a plain store after its CAS (line 352).
  The pooled values are real `BufferRecycler`s, so the test also hands the recycler's plain `_pool` link
  (`BufferRecycler.java:107`, `withPool` 250-258, `releaseToPool` 267-275) from thread to thread.
  `withPool` throws `IllegalStateException` on a recycler that is still linked, so a recycler handed out twice would show up.
  I used my own subclass (`TaggedLockFreePool`, the same shape as `JsonRecyclerPools.LockFreePool`), which avoids the static `GLOBAL` instance.
- `sym.ByteQuadsCanonicalizer` (byte-input parsers) and `sym.CharsToNameCanonicalizer` (char-input parsers).
  The root holds an immutable `TableInfo` in an `AtomicReference`.
  Each child copies the arrays before its first write and publishes them with a CAS in `release()`.
  Parsers of other documents then read those `int[]`/`String[]`/`Bucket[]` slots with plain loads.
  The class Javadoc says: "concurrently used 'child' instances can be freely used without synchronization"
  (`CharsToNameCanonicalizer.java:43-47`).
- `BufferRecycler`: its buffer slots are an `AtomicReferenceArray`.
  It was "Rewritten in 2.10 to be thread-safe" (`BufferRecycler.java:16`).

Two pieces of documented weak behaviour were kept out of the linearizability tests:
- **Concurrent merges of symbol tables may drop names.**
  `mergeChild` replaces the whole table with a CAS (`ByteQuadsCanonicalizer.java:428`, `CharsToNameCanonicalizer.java:435`).
  It also returns early when the child's count equals the root's (lines 416 / 424).
  The documentation says only that "parent's shared tables may be updated from the child instance"
  (`CharsToNameCanonicalizer.java:104-107`).
  So in the two table tests only one thread merges (`nonParallelGroup = "learner"`), and any number of threads read.
  The litmus test `ByteQuadsMergeLitmusTest` covers two concurrent merges and accepts the lost update.
- **Concurrent `releaseByteBuffer` calls may keep the smaller buffer.**
  The `get`/`set` pair is not atomic: "Could use CAS, but should not really matter" (`BufferRecycler.java:178`).
  So releases stay in one thread.

Left out:
- `ConcurrentDequePoolBase` / `BoundedPoolBase`.
  They are thin wrappers over `ConcurrentLinkedDeque` / `ArrayBlockingQueue` with no synchronization of their own;
  under `jmm` the JDK internals produce false positives (addendum B1.4).
- `ThreadLocalPool` / `BufferRecyclers`: `ThreadLocal` plus `SoftReference`, and static.
- `SerializedString`: its lazy caches are `volatile` since 2.18, after [core#1274] (`SerializedString.java:43-50`).
  Encoding goes through the static `JsonStringEncoder` and `Arrays.copyOf`,
  whose stores the checker cannot see (L21), so even the old racy version would pass.
- `JsonPointer`: an immutable object.
  `_hashCode` is a String.hashCode-style int cache with a single read; `_head` is volatile.
- `InternCache`: a static singleton `ConcurrentHashMap` subclass (static state, JDK internals).
- `StreamReadConstraints.DEFAULT` / `ErrorReportConfiguration.DEFAULT`: plain static configuration of objects with
  final fields (static state).

## Results
Random scenarios: 8 × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after.
The Lincheck classes add one custom scenario each, except `BufferRecyclerTest`.
`hunt-run-class` ran `jmm` first and stopped after the pass, so `sc` and `classic` were not run.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LockFreePoolTest | com.fasterxml.jackson.core.util.RecyclerPool$LockFreePoolBase | release(id), acquire() through acquireAndLinkPooled / releaseToPool of BufferRecyclers | not run | not run | PASS (18 s) | NO-FINDING |
| com.fasterxml.jackson.core.sym.ByteQuadsCanonicalizerTest | com.fasterxml.jackson.core.sym.ByteQuadsCanonicalizer | learn(q) (one thread), peek(q) | not run | not run | PASS (12 s) | NO-FINDING |
| com.fasterxml.jackson.core.sym.ByteQuadsMergeLitmusTest | com.fasterxml.jackson.core.sym.ByteQuadsCanonicalizer | litmus: two concurrent learn+merge, then a lookup | not run | not run | PASS (exhausted, 6 executions) | NO-FINDING |
| CharsToNameCanonicalizerTest | com.fasterxml.jackson.core.sym.CharsToNameCanonicalizer | learn(q) (one thread), peek(q) | not run | not run | PASS (16 s) | NO-FINDING |
| BufferRecyclerTest | com.fasterxml.jackson.core.util.BufferRecycler | releaseByteBuffer (one thread), allocByteBuffer | not run | not run | PASS (5 s) | NO-FINDING |

Notes on what the tests check:
- `LockFreePoolTest` uses the test class run sequentially (a LIFO stack) as the specification.
  That is stronger than the pool's promise ("Instance acquired (pooled or just constructed)"), and it holds here.
  With two operations per thread, no CAS loop can fail three times, so the retry limit (lines 346, 362) is never reached.
  The custom scenario makes the pusher's first CAS fail against a pop.
  The pusher then rewrites its node's plain `next`, and the popper's next pop must read the rewritten value.
  A stale `next` would bring back a node that was already popped, and `withPool` would throw.
- `ByteQuadsMergeLitmusTest` saw all three allowed outcomes: `(n2, n3)`, `(n2, null)` and `(null, n3)`, twice each.
  So the lost update of concurrent merges is real (by design, see Scope).
  It never saw a wrong name, an exception, or a root that lost both names.

## Findings
None.
Every cross-thread hand-off in these structures goes through a volatile or CAS access on both sides,
so the plain accesses they order cannot race:
- the `AtomicReference` head of the pool, which orders the plain `Node.next` and `BufferRecycler._pool`;
- the `AtomicReference<TableInfo>` of the symbol-table roots (final fields plus copy-on-write arrays);
- `AtomicReferenceArray.getAndSet/get/set` in `BufferRecycler`.

The one plain store that does race is the popper's `currentHead.next = null` (`RecyclerPool.java:352`).
Another popper can read it, but only after the first popper's CAS has moved `head`, so the second popper's CAS fails.

## Tool gaps and limitations met
- `ByteQuadsMergeLitmusTest.jmm` logged `[WARN] Failed to get object field offset for field arg$1` twice.
  That is the field the `thread { … }` lambdas capture.
  The exploration still finished exhaustively, with the expected outcomes.
- Field-name strings and `char[]` buffers are created once, outside the checker, in top-level or companion values.
  A `String` built by string concatenation inside an operation is allocated by the JDK and would change identity on
  replay (L15).
- `Arrays.copyOf`, used by the tables' copy-on-write, is invisible to the checker (L21).
  This does not weaken these tests, because the copy is private to the child until the publishing CAS.
  It does mean that a missing copy-on-write would only be caught through the child's later plain writes.

## Notes
- `ByteQuadsCanonicalizer.createRoot(int)` is protected.
  The two ByteQuads test classes therefore live in the package `com.fasterxml.jackson.core.sym`.
  `createRoot()` seeds from `System.currentTimeMillis()`, which is not deterministic.
- `CharsToNameCanonicalizer` canonicalizes only when the owning factory has `CANONICALIZE_FIELD_NAMES`.
  So the test builds a `JsonFactory` once, outside the checker, with `INTERN_FIELD_NAMES` disabled,
  which keeps the static `InternCache` out of the scenario.
- No wrong tests, no timeouts, no crashes.
- Upstream: nothing to check, since there are no candidates.
  The source cites [core#1260] (LockFreePool growth, the reason for its deprecation) and [core#1274]
  (SerializedString volatile).
