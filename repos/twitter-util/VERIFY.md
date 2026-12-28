# twitter/util (util-core_2.13 24.2.0) — verification of the second run

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `Promise.become` lets an older interrupt overwrite a newer one (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | State machine and `link`/`raise0` re-read in `sources/`; interleaving re-derived and matched to the trace; `classic` re-run (FAIL); new handler test under `classic` (FAIL: the next producer's handler gets the older interrupt); full contract sentence and its context; real-time order of the two raises; upstream (GET) |
| F2. `Utf8Bytes.toString` can return `null` (JMM-SPEC-ONLY) | **SPEC-ONLY** | Source lines 46, 53-59; jmm graph (`rf` of the two reads); litmus encodings checked against `herd/README.md`; both re-run with `hunt-herd`: JAM21 Sometimes, AArch64 Never |
| G1 (tool gap). Replay crash on Local's `ThreadLocal[ContextRef]` | Lincheck defect **L20** (tool) | Log line, `Local.scala:6958-6981`; not trace collection (L29), not an identity change (L15/L16) |
| AsyncSemaphoreTest v1 (WRONG-TEST) | WRONG-TEST, confirmed harmless | No candidate uses its logs; the G1 logs are v1's (byte-identical copies), which is fine for a tool gap |

## F1. `Promise.become`: an interrupt raised on the other promise while it is being linked is overwritten by that promise's older interrupt

### Source

`Promise` keeps one `@volatile state` (Promise.scala:473), changed only by the Unsafe CAS (503-504).
The states used here: a `WaitQueue` (waiting), `Transforming(waitq, other)` (forwards interrupts to `other`),
`Interruptible(waitq, handler, saved)`, `Interrupted(waitq, signal)` and `Linked` (the state is another `Promise`).

- `a.become(b)` checks `isDefined` (745) and calls `b.link(a.compress())` (751).
- `link` (880-909) always does two steps: it CASes `this` to `Linked(target)`, then merges its old state into
  `target`. Waiting → `target.continue(waitq)` (890); Transforming → `target.forwardInterruptsTo0(other, waitq)`
  (886); Interruptible → `target.setInterruptHandler0(handler, waitq)` (899); Interrupted →
  `target.raise0(s.signal, s.waitq)` (906-907). The first three merge; the last one *raises* the old signal.
- `raise0` (601-625) on a `Linked` promise goes on to the target (620); on a waiting one it CASes to
  `Interrupted(intr)` (606-608); on `Transforming` it does the same and forwards (602-604); on an `Interrupted` one
  it simply replaces the signal (622-624). An `Interruptible` one calls the handler once (612-618).

The race (agent's test, scenario `raiseB1` | `becomeAB` ‖ `raiseB2` | `interruptedA`, `interruptedB`):

1. init: `b.raise(b1)`: `b` = `Interrupted(b1)` (607).
2. T1: `b.link(a)` reads `Interrupted(b1)` (883) and CASes `b` to `Linked(a)` (906). It still has to run
   `a.raise0(b1)` (907).
3. T1: `raise0` reads a's state, the empty wait queue (601), and prepares `Interrupted(b1)` (607).
4. T2: `b.raise(b2)`: `b` is linked, go to `a` (620); `a` is waiting, CAS to `Interrupted(b2)` (607). Returns.
5. T1: CAS fails (607), retry (608), reads `Interrupted(b2)` (601), CASes it to `Interrupted(b1)` (622-623).
6. post: `a.isInterrupted` = `b1` (698); `b.isInterrupted` follows the link (697) = `b1`.

This is exactly the trace of `out/verify-logs/FindingPromiseBecomeInterruptTest.classic.log`
(`cas(Empty$#1, Interrupted#2): false`, `switch`, T2's `cas(Empty$#1, Interrupted#3): true`, then
`cas(Interrupted#3, Interrupted#4): true at Promise.raise0(Promise.scala:623)`).
In both sequential orders the record is `b2`: become first → `a.raise0(b1)`, then `b2` follows the link and replaces
it; raise first → `b` holds `b2` and `link` copies it.

### Contract

Future.scala:1579-1583 (the doc of `raise`), in full:
"Raise the given throwable as an interrupt. Interrupts are one-shot and latest-interrupt wins. That is, the last
interrupt to have been raised is delivered exactly once to the Promise responsible for making progress on the future
(multiple such promises may be involved in `flatMap` chains)."

It is not a statement about one promise only: the parenthesis extends it to `flatMap` chains, which are built with
`become` (`FutureTransformer.k`, Promise.scala:253-261, "it's safe to use `become` here"). The same doc then shows
(Future.scala:1612-1623) that the interrupt recorded on a chain is what the next producer receives when it links in:
`f = p1.flatMap(_ => p2)`; `f.raise(...)` prints the p1 handler; `p1.setValue(1)` "will print "p2 interrupt handler"".
In the code that delivery is `link` → `setInterruptHandler0` on an `Interrupted` promise, which calls the handler with
the recorded signal (899, 537-541). So the recorded signal is what "latest-interrupt wins" is about.

**The two raises are ordered in real time.** `raiseB1` is in the init part, so it returns before `raiseB2` starts;
`b2` is the latest interrupt without ambiguity. Only `become` is concurrent with `raiseB2`, and `become` itself raises
nothing new; its re-raise of `b1` (907) is internal. `classic` checks real-time order (B2 of the addendum), and no
linearization yields `b1`. So the outcome is not BY-DESIGN.

`become`'s own rule — "`this` must be unsatisfied at the time of the call, and not race with any other setters"
(Promise.scala:727-728) — is kept: `a` is unsatisfied and nobody sets it; `raise` is not a setter, and interrupts
racing with `become` are the normal case of a `flatMap` chain. The note against "Using `become` and
`setInterruptHandler` on the same promise" (710-725) does not apply: the agent's test installs no handler, and the
verifier's test installs one only in `c`'s constructor, the shape of `p2` in the doc example above.

### Effect (verifier's test)

`tests/FindingPromiseBecomeInterruptHandlerTest.kt` (new): `a = Promise.interrupts(parent)` (the promise of a
`flatMap` stage, as `transform` builds it at line 437), `b` plain, `c = new Promise(handler)`. Init `b.raise(b1)`;
parallel `a.become(b)` ‖ `b.raise(b2)`; post `parent.isInterrupted`, `a.isInterrupted`, `b.become(c)` returning what
c's handler received. Sequential results: (`b1`, `b2`, `b2`) or (`b2`, `b2`, `b2`).
`classic` FAIL (`out/verify-logs/FindingPromiseBecomeInterruptHandlerTest.classic.log`):

| Thread 1 | Thread 2 |
|---|---|
| raiseB1(): void | |
| becomeAB(): void | raiseB2(): void |
| interruptedParent(): b2 | |
| interruptedA(): b1 | |
| becomeBC(): b1 | |

The upstream producer (`parent`) got `b2` (T2's path through 602-604); the next producer `c` got `b1`, exactly once
(`link` 898-899 → `setInterruptHandler0` 541; the trace shows `f$1.apply(Intr#1)` and `seen = "b1"`).
So the latest interrupt never reaches the promise that now makes progress; the older one does.
Nothing else is lost: both CAS steps merge the wait queues (607, 623), an already-installed handler is still called
once (612-618), and nothing hangs or leaks.

Second manifestation (agent's `PromiseTest` scenario 5, `out/logs/PromiseTest.classic.log`):
`raiseB(): void` completes before `becomeAB` starts (`[0,1]`), and the same thread's next `b.isInterrupted` returns
`null`: `b` is already `Linked(a)` (906) and `a` is still waiting (695). A transient wrong answer of a query.

### Checker artefacts

None. Every racing access is the volatile `state` or its Unsafe CAS, and the failure is a plain interleaving found
by `classic` (real threads, real memory); `sc` and `jmm` agree (agent's logs). No §B1 shape (no plain accesses) and no
§B3 shape that affects `classic` (the promises are created in the test constructor, which is fine for `classic`;
`Intr` objects are created inside the operations).

### Severity: medium

The wrong (older) `Throwable` is what `isInterrupted` reports, permanently, and what the next producer's handler
receives; the newer interrupt is overwritten. The producer is still interrupted exactly once, no value or
continuation is lost, nothing leaks or hangs. That is a status query that is wrong and an advisory signal that
carries the wrong reason, not a lost update or notification (interrupts are advisory: "Raising an interrupt does not
alter the externally observable state of the `Future`", Future.scala:1585-1586). The transient `None` of the second
manifestation is also medium-or-lower.

### Upstream

Not found. Searches of twitter/util issues and pull requests ("become interrupt", "raise become", "interrupt link",
"isInterrupted", "latest interrupt", "interrupt race", "Promise interrupt lost"): no relevant hit.
Promise.scala is unchanged on `develop` (agent's copy `upstream/Promise.develop.scala` is identical to `sources/`; the
last commit touching the file is 143adbdf5b of 2023-04-11; `develop` head 8ea6954b5f of 2025-12-08).
24.2.0 is the latest release on Maven Central (metadata of 2024-05-02).

## F2. `Utf8Bytes.toString` can return `null` under the JMM — SPEC-ONLY

`str` is a plain `var` (Utf8Bytes.scala:46); `toString` (53-59) reads it at 55 and again at 58. In
`out/logs/Utf8BytesTest.jmm.log` thread 2 reads `"hi"` at line 55 (`rf` T0's write `T0:27`) and `null` at line 58
(`rf: T-1:0`): two plain reads of one location going from new to old. `sc` passes.
The Java litmus uses `S.get()`/`S.set()`, the plain mode (as in `repos/_model/herd/WrcReleaseAcquire.java.litmus`);
the AArch64 file is LDR; CBNZ; STR; LDR per thread, as `herd/README.md` maps plain accesses (no barrier matters for
read-read coherence of one location). Re-run: JAM21 `Sometimes`, AArch64 `Never`. This is addendum §B1.2's
"two plain reads of the same location going backwards": allowed by JAM21, by no hardware → SPEC-ONLY. A
`String` result is always complete (final fields), so no other outcome is in question.

## G1. Replay crash on `Local`'s ThreadLocal — Lincheck defect L20

`Local.save()` (Local.scala:6974) reads `localContextRef.get()` (6981), a `ThreadLocal[ContextRef]` whose
`initialValue` builds `new ContextRef(Context.empty)` (6967-6968). The first execution on a pre-spawned worker thread
runs `initialValue` and reads `Local$Context$.MODULE$`; the replay of the next exploration finds the `ContextRef`
already in the thread's map and reads its `ctx` field instead:

`[ERROR] Expected to replay event with label [0, 38] Read^req(com.twitter.util.Local$Context$::MODULE$) but got Read^req(ContextRef@43::ctx)`
(`out/logs/AsyncSemaphoreTest.sc.log` and `.jmm.log`, line 15, from `Local$.save(Local.scala:6974)` ←
`Promise.setInterruptHandler0(Promise.scala:526)` ← `AsyncSemaphore$Waiter.<init>`).

That is L20 ("Static state survives from one explored execution to the next"): its root cause lists "`ThreadLocal`
values. `java.lang.ThreadLocal` is not instrumented …, and the runner's worker threads are pre-spawned and reused",
and its hikaricp case is the same shape (a `ThreadLocal` value created by the same worker thread in an earlier
execution). Not L29: the error comes during exploration, with no "Non-determinism found" and no
"Reporting the first execution" in the log. Not L15/L16: the divergence is a different control path, not an object
number that changed; the `[WARN] Failed to get object field offset for field arg$1` (an L16 symptom) appears but is
not what fails.

## AsyncSemaphoreTest v1 (WRONG-TEST)

The agent's v1 labelled `acquire` by polling its future after the call returned; it is correctly dropped.
`out/logs/AsyncSemaphoreTest.sc.log` and `.jmm.log` are byte-identical to the `run1-wrongtest` copies, so the only
use of v1's logs is G1, a crash in library code (the `Waiter` constructor) that does not depend on the labelling.
F1 rests on `FindingPromiseBecomeInterruptTest`, `PromiseTest` and the verifier's handler test; F2 on
`Utf8BytesTest` and herd. No candidate relies on AsyncSemaphore logs. v2 passes `classic`.

## Runs made by the verifier

All from `.`, `HUNT_LOG_DIR=repos/twitter-util/out/verify-logs`, JDK 17. Three `hunt-*` calls in total.

| Call | Result |
|---|---|
| `bin/hunt-run repos/twitter-util FindingPromiseBecomeInterruptTest classic 120` | FAIL, 11.6 s; `interruptedA(): b1`, `interruptedB(): b1` |
| `bin/hunt-compile repos/twitter-util repos/twitter-util/tests/FindingPromiseBecomeInterruptHandlerTest.kt` | compiled (only the new file) |
| `bin/hunt-run repos/twitter-util FindingPromiseBecomeInterruptHandlerTest classic 120` | FAIL, 20.1 s; `interruptedParent(): b2`, `interruptedA(): b1`, `becomeBC(): b1` |
| `bin/hunt-herd repos/twitter-util/herd/Utf8BytesToString.java.litmus` (free) | `Sometimes 1 6` |
| `bin/hunt-herd repos/twitter-util/herd/Utf8BytesToString.litmus` (free) | `Never 0 6` |

The handler test's `sc`/`jmm` methods exist for the convention but were not run (its constructor and `c`'s handler go
through `Local`, G1).

Edited: `explanations/F1.md` (brief: the two raises are ordered, the effect on the next producer; new section
"What the next producer receives"). `stories/F1.json` checked unchanged: 9 steps, 0 problems.
