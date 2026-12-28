# twitter/util — com.twitter:util-core_2.13:24.2.0

## Scope
util-core 24.2.0 is the newest release on Maven Central (metadata of 2024-05-02); `Promise.scala` and
`Utf8Bytes.scala` on the default branch `develop` are byte-identical to the tested sources (fetched 2026-12-08,
copies in `upstream/`). JDK 17. The library has no relaxed-order accesses at all: no `lazySet`, `putOrdered*`,
`setRelease`, `setOpaque` or `VarHandle` (grep over `sources/`). Its concurrency is `synchronized`, `@volatile`,
`java.util.concurrent.atomic` and one `Unsafe` CAS (Promise). So §3a item 2 (plain fields read without the lock)
came first, then the lock-free core:

1. `com.twitter.util.Memoize.snappable`: the memo table `memo` is a plain `var` (Memoize.scala:86), read without
   the lock on the fast path of `apply` (line 162, "Look in the (possibly stale) memo table").
2. `com.twitter.io.Utf8Bytes.toString`: a racy single-check cache (`str`, Utf8Bytes.scala:46) that reads the
   plain field twice (lines 55 and 58). The class is documented "@note This class is thread-safe." (line 40).
3. `com.twitter.util.Promise`: the lock-free state machine under every `Future`. Volatile `state` plus Unsafe CAS
   (Promise.scala:473, 503-504). "Promises are concurrency-safe, using lock-free operations throughout." (406).
4. `com.twitter.concurrent.AsyncSemaphore`, which is also `AsyncMutex` (`AsyncMutex extends AsyncSemaphore(1, …)`,
   AsyncMutex.scala:18). An AtomicInteger counter plus a ConcurrentLinkedQueue of waiters, and a spin hand-off in
   `pollWaiter` (AsyncSemaphore.scala:69-79, 117-124, 141-161). "Calls to acquire() and acquireAndRun are
   serialized, and tickets are given out fairly (in order of arrival)." (lines 24-25).

The brief's starting point "AsyncQueue: state in an AtomicReference" is wrong for 24.2.0. `AsyncQueue` keeps
`state` and an `ArrayDeque` under `synchronized` (AsyncQueue.scala:34-45), so it was left out: a locked state
machine cannot differ between `sc` and `jmm`, and the budget allows four structures.
Also left out:
- `Var`/`UpdatableVar`: volatile `value`/`parties`, updates under the lock (Var.scala:494-519).
- `Serialized`: AtomicInteger plus a CLQ.
- `Broker`/`Offer`: an AtomicReference state machine whose callbacks need `Local`, see G1.
- `Once`: volatile double-checked locking, correct by the JMM.
- `CloseOnce`, `Pool`, `HealthyQueue`, `TokenBucket.newBoundedBucket`, `StateMachine`, `ReferenceCountingTimer`:
  `synchronized`.
- `WindowedAdder`, `TokenBucket.newLeakyBucket`: statistics on a `LongAdder`, `private[twitter]`.
- `LocalScheduler.Activation`: thread-confined by its doc.
- `WorkQueueFiber`: `private[twitter]`, abstract, needs a scheduler.
- `LastWriteWinsQueue`: AtomicReference only, see Notes.
- The Future combinators: callbacks go through `Local.save()`, see G1.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| MemoizeTest (v2, in `tests/`) | com.twitter.util.Memoize.snappable | `apply(k)`, k ∈ {2, 3}; 2 custom + 3 random scenarios (2×2, +1/+1), 500 executions each | not run | not run | PASS | NO-FINDING |
| MemoizeTest v1 (with `snap()`) | same | `apply`, `snap`; 1 custom + 8 random, 1000 executions | TIMEOUT (scenarios 1–3 PASS) | TIMEOUT (scenario 1 PASS) | FAIL: checker hang inside `snap()` (G2) | TOOL-GAP; test changed (Notes) |
| Utf8BytesTest | com.twitter.io.Utf8Bytes | custom: `toString` ‖ `toString` | not run | PASS | FAIL | JMM-SPEC-ONLY (F2) |
| PromiseTest | com.twitter.util.Promise | 5 custom scenarios: two setters; set vs raise; `become` vs set; `become` vs raise; flatMap-shaped raise vs `become` | FAIL | FAIL | FAIL | BUG-SC (F1, scenario 5); scenarios 1–4 PASS under all three |
| FindingPromiseBecomeInterruptTest | com.twitter.util.Promise | custom: `raise(b1)`; `a.become(b)` ‖ `b.raise(b2)`; `isInterrupted` ×2 | FAIL | FAIL | FAIL | BUG-SC (F1) |
| AsyncSemaphoreTest (v2, in `tests/`) | com.twitter.concurrent.AsyncSemaphore (1 permit, as AsyncMutex) | 4 custom: `acquire`/`release`/`fail`, then `state()` | PASS | not run (v1: FAIL, checker internal error G1) | not run (v1: FAIL, checker internal error G1) | NO-FINDING (classic); sc/jmm blocked by TOOL-GAP G1 |
| AsyncSemaphoreTest v1 | same | same | FAIL | FAIL (G1) | FAIL (G1) | WRONG-TEST (fixed, Notes) |

The `hunt-*` budget used was 12 of 18 calls: 1 fetch, 3 compiles, 8 runs. No jcstress run was made, because there is
no store-buffering candidate.

## Findings

### F1. `Promise.become` lets an older interrupt overwrite a newer one, and hides interrupts while it links — BUG-SC
- Test: `tests/FindingPromiseBecomeInterruptTest.kt`, logs:
  `out/logs/FindingPromiseBecomeInterruptTest.{classic,sc,jmm}.log`. The second manifestation is scenario 5 of
  `tests/PromiseTest.kt`, logs `out/logs/PromiseTest.{classic,sc,jmm}.log` and the first-order run
  `out/logs/PromiseTest.run1.*.log`.
- Explanation for readers: `explanations/F1.md`; state story: `stories/F1.json`.
- Scenario and results (identical under classic, sc and jmm):

  | Thread 1 | Thread 2 |
  |---|---|
  | raiseB1(): void | |
  | becomeAB(): void | raiseB2(): void |
  | interruptedA(): b1 | |
  | interruptedB(): b1 | |

  Every sequential order ends with `b2`. If `become` runs first, `b2` follows the link to `a`. If the second raise
  runs first, `become` copies `b2` from `b`.
  Second manifestation (PromiseTest scenario 5):

  | Thread 1 | Thread 2 |
  |---|---|
  | becomeAB(): void | raiseB(): void |
  | interruptedA(): b | interruptedB(): null |
  | interruptedA(): b | |

  The thread's own completed `raise` on `b` is not visible to its next `b.isInterrupted`.
- Explanation: `a.become(b)` calls `b.link(a)` (Promise.scala:751). For an interrupted `b`, `link` CASes b's state to
  `a` (line 906) and only afterwards raises b's old signal on `a`: `else target.raise0(s.signal, s.waitq)`
  (line 907). In the gap:
  - a `raise` on `b` follows the link (line 620) and interrupts `a` (line 607). Thread 1's `raise0` then fails its
    CAS, retries, and replaces `Interrupted(b2)` with `Interrupted(b1)` (lines 622-624);
  - `b.isInterrupted` follows the link to an `a` that is still `Waiting` and returns `None` (lines 694-699).

  All accesses are the volatile `state` and the Unsafe CAS, so this is a plain interleaving bug. The stale record is
  what `isInterrupted` returns (698), what a handler installed later receives (541), and what a later link or
  forward passes on (590, 907).
- Contract: `Future.raise`, Future.scala:1579-1583: "Interrupts are one-shot and latest-interrupt wins. That is, the
  last interrupt to have been raised is delivered exactly once to the Promise responsible for making progress on the
  future". `become`, Promise.scala:702-703 and 727-729: "`become` declares an equivalence relation: `this` and
  `other` are the ''same''. [...] Note that `this` must be unsatisfied at the time of the call, and not race with any
  other setters." The test keeps that rule: `a` is unsatisfied, nobody sets it, only `b` is interrupted, and no
  interrupt handler is installed.
- Hardware: not applicable (an interleaving; no reordering needed).
- Upstream: not found. Issue/PR searches on twitter/util for "become interrupt", "raise become", "isInterrupted",
  "interrupt race" and "link Interrupted" found nothing relevant. The code is unchanged on `develop` (last commit
  2025-12-08).
- Confidence: high that the behaviour is real: three checkers, a two-thread scenario, explained line by line from the
  trace. Medium that the maintainers will treat it as a bug. Interrupts are advisory, the window is a few
  instructions, and the newer interrupt was already delivered to `a` before it was overwritten. What is lost is the
  record that `isInterrupted`, later handlers and later links read. A test with an interrupt handler on `a`, run
  under `classic` (handlers need `Local`, G1), would show whether a later handler receives `b1`. That was not run.

### F2. `Utf8Bytes.toString` can return `null` under the JMM (read-read incoherence of a racy cache) — JMM-SPEC-ONLY
- Test: `tests/Utf8BytesTest.kt` (it is already a single custom scenario), logs `out/logs/Utf8BytesTest.{jmm,sc}.log`;
  herd: `herd/Utf8BytesToString.java.litmus`, `herd/Utf8BytesToString.litmus`.
- Scenario and results (jmm):

  | Thread 1 | Thread 2 |
  |---|---|
  | string(): hi | string(): null |

- Explanation: `toString` (Utf8Bytes.scala:53-59) is
  `if (str == null) { str = Buf.decodeString(buf, UTF_8) }; str`. `str` is a plain field (line 46). In the graph,
  thread 2's first read (line 55) takes thread 1's `"hi"` (`rf: T0:27`), and its second read (line 58) takes the
  initial `null` (`rf: T-1:0`). These are two plain reads of one location by one thread, going from new to old.
  JLS §17.4 does not forbid it for plain accesses. A non-null result is always complete, because `String`'s fields
  are final (the graph shows the `Freeze` of `value` and `coder`). `sc` passes.
- herd7: JAM21 (`Utf8BytesToString.java.litmus`, the same control flow in both threads) **Sometimes**. AArch64 as
  HotSpot compiles it (LDR; CBNZ; STR; LDR in both threads) **Never**. Read-read coherence holds on the hardware, so
  the outcome needs the JIT to reorder two loads of the same field. Addendum B1.2 classes that as `JMM-SPEC-ONLY`.
- Contract: "@note This class is thread-safe." (Utf8Bytes.scala:40). The comment at line 54 says "multiple threads
  may race to set `str`, however doing so is safe". `null` from `toString` would violate both. The textbook fix is
  `val s = str` once.
- Hardware: not reproducible on x86 or AArch64 (both keep read-read coherence); no jcstress run.
- Upstream: unchanged on `develop`; issue/PR search "Utf8Bytes" on twitter/util: none.
- Confidence: high that JLS/JAM21 allow it and that hardware does not. Low that a current HotSpot shows it.
  Recorded for the record, not a bug in practice.

## Tool gaps and limitations met
- **G1 — ThreadLocal state of the checker's worker threads breaks replay (sc/jmm, crash).** `Local.save()`
  reads a `ThreadLocal[ContextRef]` whose `initialValue` creates the `ContextRef` (Local.scala:6967-6968, 6974,
  6981).
  The first execution on a worker thread runs `initialValue` and reads `Local$Context$.MODULE$`. Later executions
  find the `ContextRef` already there, so the replay diverges:
  `IllegalStateException: Expected to replay event with label [0, 38] Read^req(com.twitter.util.Local$Context$::MODULE$)
  but got Read^req(ContextRef@43::ctx)` (EventStructure.kt:1051), "Wow! You've caught a bug in Lincheck", under `sc`
  and `jmm` (`out/logs/AsyncSemaphoreTest.{sc,jmm}.log`, first test version; the crash is in the `Waiter`
  constructor, AsyncSemaphore.scala:152 → Promise.scala:54 → 526, a path identical in v2). `classic` is unaffected.
  Consequence: every Promise operation that saves the local context cannot be checked by the event-structure checker.
  That covers `respond`, `transform`/`map`/`flatMap`, `setInterruptHandler`, the `InterruptHandler` mix-in, `raise` on
  a promise with a handler (`Local.let`), and with them AsyncSemaphore/AsyncMutex waiters, Broker/Offer and most of
  the Future API. PromiseTest therefore uses only handler-free, callback-free operations. This is the same shape as
  the per-thread `ThreadLocal` objects suspected in `repos/hystrix` (G4 there), now demonstrated.
- **G2 — the checker hung while instrumenting a class first loaded inside an operation (jmm, false "hung").**
  MemoizeTest v1's `snap()` sorted keys with Kotlin's `sorted()`. Under `jmm` the post-part `snap()` was reported
  "The execution has hung". The thread dump shows `LincheckClassFileTransformer.transform`, with
  `[WARN] Unable to transform kotlin/collections/ArraysKt___ArraysKt` (`out/logs/MemoizeTest.run1-snap.jmm.log`).
  Every result before it was correct (21, 31). Removing `snap()` removed the problem.
- `[WARN] Failed to get object field offset for field arg$1/arg$2` (lambda captures, seen in `repos/scala` G2)
  appears in the Memoize and AsyncSemaphore logs. No run failed because of it.
- MemoizeTest v2 passed `jmm` only (sc/classic not run, by the run order). Per addendum B2 that checks the causal,
  not the real-time, order. The v1 `classic` run passed the first three scenarios, including the custom race on two
  keys, before its timeout.
- The jmm model check of Memoize cannot show a reader seeing default fields of the published immutable map.
  `Map1`/`Map2` keep their entries in constructor-parameter fields that scalac stores before the super-constructor
  call, and the checker does not record those stores (`repos/scala` G1). Those fields are final anyway, so the
  publication is safe by JLS §17.5.

## Notes
- **WRONG-TEST, fixed: AsyncSemaphoreTest v1.** Its `acquire()` labelled a call "granted" by polling the returned
  future after `acquire` had returned. A concurrent `release` could satisfy a queued waiter in between, so `classic`
  reported a false non-linearizable history (`out/logs/AsyncSemaphoreTest.run1-wrongtest.classic.log`). v2 labels
  the call by the kind of future, which the CAS of `acquire` decides: a queued `Waiter` is a `Promise` (line 152),
  and an immediate permit or failure is a constant future (lines 145, 150). v2 passes `classic`
  (`out/logs/AsyncSemaphoreTest.classic.log`). Its `sc`/`jmm` were not re-run: G1 hits the same `Waiter` constructor.
- **PromiseTest was run twice.** In run 1 (`out/logs/PromiseTest.run1.*.log`) the become-vs-raise scenario came 4th
  and failed, so the flatMap-shaped scenario (raise on a `Promise.interrupts(parent)` promise while it `become`s a
  promise that forwards to `d`) never ran. Run 2 moved it before the failing one. It passes under all three checkers
  (`out/logs/PromiseTest.*.log`): `d` always receives the interrupt.
- **MemoizeTest v1 → v2:** `snap()` was dropped (G2), and the random scenarios were cut from 8×1000 to 3×500. A second
  custom scenario was added with key 2 memoized before the threads start (fast-path read of a published table).
- **Comment edit after the last compile:** the header comment of `tests/Utf8BytesTest.kt` was corrected
  (contract lines 36-41, not 34-38). The code is unchanged.
- `TwitterWarmUp` (`tests/TwitterUtilSupport.kt`) runs every tested structure once on the plain JVM before the checker
  starts, so Scala module objects (Promise's Unsafe offsets, `WaitQueue.Empty`, `Local`, the scheduler) are
  initialised outside it.
- **Source-level observation, not a concurrency issue and not tested:** `LastWriteWinsQueue.isEmpty` returns
  `item.get.isDefined` (LastWriteWinsQueue.scala:50, also on `develop`), the opposite of its name.
- util-core contains no copy of a structure the first run tested (JCTools, Agrona, ConcurrentLinkedHashMap,
  DataCarrier, the Pulsar maps).
