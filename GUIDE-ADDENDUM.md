# JMM bug hunt — addendum for the second run (100 more repositories)

Read `GUIDE.md` first. This file records what the first run (40 repositories, 88 confirmed findings)
taught us; **where the two differ, this file wins.**

## A. Scout mode (how every repository is tested in this run)

CPU time is the scarce resource: two cores, shared by every agent; each `hunt-*` call queues.

- **Hard cap: 10 `hunt-*` calls in total**, fetch and compile included (`hunt-herd` is free and unlimited).
  Plan them before you start: 1 fetch (2 if a second artifact is needed), 1 compile (2 if the first fails),
  then one `hunt-run-class` per test class, and one spare call for a minimized finding test.
- Read the sources first (free). Pick **at most 3 structures**, in the order of `GUIDE.md` §3a.
  Write all test classes, compile once, run each class once:
  `bin/hunt-run-class repos/<slug> <Class> 100` (runs `jmm`; then `sc` only if `jmm` fails; then `classic`
  only if `sc` fails). A timeout of 100 seconds per checker is enough for a custom scenario; a run that needs
  more is a TIMEOUT result. Every call must end within the 10-minute limit of your shell tool: never detach one.
- Prefer **custom scenarios** aimed at one suspicion (`iterations(0)`, seconds to run) over random ones;
  with random scenarios keep `iterations(8).invocationsPerIteration(1000)`, 2 threads × 2–3 operations.
- No jcstress, no tool-gap reproducers, no re-runs "to be sure". A TIMEOUT or CRASH is a result: record it.
- New script options: `HUNT_INTRANSITIVE=1 bin/hunt-fetch …` fetches jars without their dependencies
  (for libraries with huge closures; add the few jars class loading asks for the same way), and
  `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check" bin/hunt-compile …` accepts libraries compiled with a
  newer Kotlin than the bundled 2.2 compiler.
- If the newest release needs a newer JDK than 21 (class file version errors), use the newest release that
  loads, record the version you tested in `RESULT.md` and `findings.json`, and delete the unused jars from `lib/`.
- A second agent (the verifier) re-checks every candidate you report, and the lead reviews both.
  Report candidates honestly as *candidates*: say what you verified and what you did not.

## B. What the first run taught us about the checker

### B1. `jmm` failures that are NOT bugs (the checker's model is more permissive than JAM21)

A `jmm`-only failure is a *candidate* until a herd7 litmus test (`bin/hunt-herd`, free) agrees.
Shapes that the checker allows although the formal model of Java access modes (JAM21) forbids them —
classify these `LINCHECK-FALSE-POSITIVE (model)`, never as bugs:

1. **Relayed visibility**: thread A writes `x` (plain); thread B reads A's value of `x` and then publishes
   something with a volatile/CAS/release write; thread C sees B's publication, reads `x` and gets the old
   value. Recognise it by a third thread whose only link to the writer is another thread's read.
2. **No per-location coherence for plain accesses**: a thread writes `x` (plain) and then reads back an
   *older* value of `x`; or two writers each read back the other's value. (Two plain *reads* of the same
   location by one thread going backwards, `new` then `old`, IS allowed by JAM21 — but by no hardware:
   that one is `JMM-SPEC-ONLY`.)
3. **Plain reads around a CAS/volatile access of the same thread** are ordered by JAM21 but not always by
   the checker.
4. **JDK internals**: a failing read *inside* `ConcurrentHashMap`, `LongAdder`/`Striped64`,
   `ConcurrentSkipListMap`, `ConcurrentLinkedQueue`, `StampedLock` … (look at the frames of the racing
   events in the execution graph) is the checker mis-modelling the JDK class, not the library's bug.
5. **Fences are not modelled** (except `VarHandle.fullFence/acquireFence/releaseFence`):
   `VarHandle.storeStoreFence/loadLoadFence`, `Unsafe.fullFence/loadFence/storeFence/storeStoreFence`.
   Consequence: **every `StampedLock` optimistic read fails falsely under `jmm` on JDK 17**, and so does any
   hand-written sequence lock that relies on those fences. Test such structures with `sc`/`classic` and
   report the `jmm` failure as `LINCHECK-FALSE-POSITIVE (tool)`.

**JAM21 is not the last word either.** It forbids one family of executions that real hardware produces: store
buffering where each thread reads back its own release store with a volatile read before reading the other
thread's location (`X.setRelease(1); a = X.getVolatile(); b = Y.getVolatile()` against the mirror image).
JAM21 treats two volatile reads in a row as a fence; HotSpot compiles them to plain loads, x86-TSO and the Arm
model answer `Sometimes`, and jcstress shows the outcome on x86 (`repos/hazelcast/herd/SbRfiReleaseVolatile.*`).
So a `jmm` failure is a false positive of the model only if JAM21 **and** the hardware models for HotSpot's
instructions forbid it; when JAM21 says `Never` but x86-TSO or the Arm model says `Sometimes`, record all
three results ("models disagree") and judge the candidate on the hardware models.
An x86 litmus file (`*.x86-litmus`) runs with
`HERDLIB=$H/herd/herdtools7-7.58/herd/libdir herd7 -model x86tso-mixed.cat <file>`; on x86 every load and every
plain, opaque or release store is a `MOV`, a volatile store is a `MOV` followed by a locked instruction, a CAS is
`lock cmpxchg`.

**HotSpot's allocation barrier makes most "unsafe publication" unobservable.** On AArch64 every allocation of
an object that escapes is followed by a store-store barrier (`dmb ishst`) in all tiers — the interpreter
(`TemplateTable::_new`, and again at every `return` of a `void` method, i.e. at the end of every constructor),
C1 (`C1_MacroAssembler::initialize_object`) and C2 (`MemBarStoreStore` in `PhaseMacroExpand::
expand_initialize_membar`, or the `MemBarRelease` that ends a constructor writing a final field).
So every store that precedes a later `new` of an escaping object is ordered before every store after it.
An Arm litmus test for "reader sees default field values of a published object" must therefore contain
`DMB ISHST` wherever the writer allocates between the data stores and the publishing store; in practice the
shape survives only when the data stores come *after* the last allocation (fields of an existing object set and
then published by a plain store with no allocation in between, C1/C2-compiled constructor bodies that are not
folded into the allocation), and two first-run findings were withdrawn for missing this (`SPEC-ONLY`).

Shapes that ARE real under relaxed memory (JAM21 `Sometimes`, and the Arm model too):
store buffering (also real on x86), unsafe publication through a plain field or array slot (reader sees
default field values of a non-final-field object), a stale plain read after a `lazySet`/release write on the
other side of a flag protocol, a seqlock read without the acquire fence.

### B2. An `sc` PASS is weaker than a `classic` PASS

The event-structure checker (`sc`, `jmm`) verifies results against the *causal* order of events, not against
real time: an operation that finished before another one started is not necessarily ordered.
So a real-time (linearizability) violation can pass `sc`. When your suspicion is a plain interleaving bug,
run the `classic` method explicitly (`bin/hunt-run repos/<slug> <Class> classic 150`).
The `classic` checker has its own blind spots: it never switches threads inside
`AtomicX.updateAndGet/getAndUpdate/accumulateAndGet` lambdas, and a loop of ≥ 10 iterations in the initial
part of a scenario ends the exploration after one invocation (a false PASS).

### B3. Things that crash the checker or produce false failures under all three checkers (tool gaps)

Avoid them in the test; when the library itself does it, record `TOOL-GAP` and move on.

- Objects created **outside** the instrumented scenario and touched inside it: singletons, `static` fields,
  objects captured from the test class by a lambda, `Enum.values()[i]`, `java.lang.reflect.Proxy` handlers,
  Mockito mocks → `NullPointerException` in `get*AccessMemoryLocation` or "Expected to replay event…".
  **Create every object under test inside the test's operation/constructor**; copy scalar parameters into
  locals before creating lambdas.
- **Static state survives between invocations** (static caches, static counters, global registries,
  lazily initialised singletons) → the second invocation sees leftovers and "fails". Do not test static
  structures; instantiate.
- Java `record` classes with fields accessed in the scenario → `IllegalStateException: Cannot get object
  offset of field`. `Object.clone()` of a non-array → NPE. An out-of-bounds array read → internal checker
  error instead of `ArrayIndexOutOfBoundsException`. `Arrays.copyOf` is invisible to the checker.
- A value written with a different type than the location's (a `long` into a `byte[]` through `Unsafe`,
  `VarHandle.set(longField, int)`) → `ClassCastException` inside the checker. Off-heap memory is not
  modelled at all.
- `LockSupport.unpark` through `Unsafe.unpark(Object)`, named `Thread` subclasses joined inside the
  scenario, thread pools, timers: do not start threads inside operations; use direct/recording executors.
- Kotlin `suspend` operations and `startCoroutine` fail under `sc`/`jmm` (replay errors); test only the
  non-suspending API.
- The checker calls `equals` on receivers of analysed method calls: a user `equals` with side effects or
  one that takes locks may run at surprising points (false hangs).
- JDK 21 only: stream pipelines with lambdas inside the tested code → `InaccessibleObjectException`.
- Reflection writes, `MethodHandle` writes, `VarHandle` bitwise read-modify-writes, blocking
  `take()/put()` of JDK queues (hang) — as in `GUIDE.md` §5.
- Long retry loops and lock-heavy code are slow under `sc`/`jmm` → TIMEOUT. Keep scenarios at 2 threads
  with 1–3 operations each.
- Reports label plain accesses `Volatile` under `sc` and carry no line numbers for some frames: read the
  `jmm` report for access modes.

### B4. What counts as a contract

The single most common reason a candidate died in the first run was a missing contract:

- "false/null means full/empty" **without a documented guarantee** → by design (ten queues of the first run);
- statistics, sizes, `isEmpty()`, snapshots, approximate caches, rate estimates → by design unless the
  Javadoc promises exactness;
- classes not documented (or evidently used) as thread-safe → wrong test;
- a race that needs the *client* to break the class's documented usage protocol → wrong test.

Quote the sentence that is violated, with file and line (or URL). No quote → not a finding.

## C. Deliverables of the scout

In `repos/<slug>/`: `tests/*.kt`, `out/logs/`, `herd/*.litmus` (if any), `coordinates.txt` (written by
`hunt-fetch`), `RESULT.md` in the format of `GUIDE.md` §7, **and `findings.json`**:

```json
{
  "slug": "<slug>", "repo": "<owner/name>", "artifacts": ["g:a:v"], "jdk": 17,
  "structures": [
    {"fqn": "pkg.Class", "test": "tests/XTest.kt", "operations": "offer/poll",
     "classic": "PASS|FAIL|TIMEOUT|CRASH|not run", "sc": "…", "jmm": "…",
     "verdict": "NO-FINDING|CANDIDATE|BY-DESIGN|TOOL-GAP|WRONG-TEST"}
  ],
  "candidates": [
    {"key": "F1", "title": "one line", "structure": "pkg.Class",
     "class": "BUG-SC|BUG-JMM-SB|BUG-JMM-WEAK|JMM-SPEC-ONLY|LINCHECK-FALSE-POSITIVE|BY-DESIGN",
     "test": "tests/FindingXTest.kt", "checkers": {"classic": "…", "sc": "…", "jmm": "…"},
     "explanation": "2–4 sentences naming the racing accesses with file:line and access modes",
     "contract": "the quoted sentence that is violated, with its location; or 'none found'",
     "herd": "herd/X.java.litmus: JAM21 Sometimes|Never; herd/X.litmus: Arm Sometimes|Never; or 'not run'",
     "upstream": "known (#123) | fixed in v… | not found | not checked",
     "confidence": "high|medium|low"}
  ],
  "tool_gaps": [{"title": "…", "effect": "crash|false failure|hang", "test": "tests/… or n/a"}]
}
```

Put a failure caused by the checker itself (B1 or B3) in `candidates` with class `LINCHECK-FALSE-POSITIVE`
*only when it looked like a bug report* (a Lincheck failure with a trace), and always in `tool_gaps`.
`"candidates": []` is a perfectly good result.

Your final message to the lead must be short (the lead reads the files): three lines —
`RESULT: <slug> structures=<n> candidates=<n> (keys with class) toolgaps=<n>`, one line saying what
could not be tested and why, one line with anything the lead must know.

## D. Verdict vocabulary of this run (used by the verifier and the lead)

| Verdict | Meaning |
|---|---|
| `REAL-BUG` | Violates a documented or evident contract and can happen on a real JVM: reproduced by an interleaving (`classic`/`sc`), by jcstress on x86, or allowed by JAM21 **and** by the Arm model for HotSpot's instruction sequence. |
| `LINCHECK-FALSE-POSITIVE` | The reported failure cannot happen; the checker is at fault. *model*: the relaxed model allows what JAM21 **and** the hardware models (x86-TSO, Arm) forbid (B1). *tool*: an unmodelled API, crash or leftover state produced the failure (B1.5, B3). |
| `SPEC-ONLY` | Allowed by JAM21, but not by the Arm/x86/POWER models for the code HotSpot emits. Not a bug in practice, not a checker error. |
| `BY-DESIGN` | Real behaviour that the documentation allows. |
| `WRONG-TEST` | The test asserted something the class never promised, or misused it. |
| `UNVERIFIED` | Plausible, but the evidence required above is missing. |
