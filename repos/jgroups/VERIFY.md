# Verification — belaban/JGroups, org.jgroups:jgroups:5.5.8.Final (JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentBlockingRingBuffer.poll` erases a concurrent successful `offer` on a full buffer; buffer stuck (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | Source of `offer`/`poll`/`drainTo` re-read; `classic` re-run (FAIL, same results); new real-thread stress test without Lincheck (FAIL: buffers of 1 and 16 slots stuck at once); upstream master, 5.5.x, Maven Central, JIRA |
| F2 `ConcurrentBlockingRingBuffer`: `poll` null during an in-flight `offer`, `offer` false during `drainTo` (BY-DESIGN) | BY-DESIGN | Both traces checked against the source; the first shape is described in the class Javadoc, the second is the documented "decrement after removal" order and a "false means full" answer with no exactness promised; no element lost, final state consistent |
| F3 `ConcurrentLinkedBlockingQueue` not linearizable (BY-DESIGN) | BY-DESIGN | Both traces checked against the source; reservation of `size` before linking and a `poll()`-loop `drainTo`; nothing lost, `size` never drifts; no JGroups contract beyond "multiple producers, single consumer" |

The `Table` entry (sc/jmm TIMEOUT, classic PASS) is a tool limitation, not a candidate; not re-run.

## F1. `ConcurrentBlockingRingBuffer.poll()` of a full buffer erases the element of a concurrent `offer()` that returned `true`, and the buffer stays stuck

**Source** (`sources/org/jgroups/util/ConcurrentBlockingRingBuffer.java`, read by the verifier).
`offer` (lines 116–126): `size.getAndUpdate(INCR)` (117, CAS loop on an `AtomicInteger`), check `old_size < capacity`
(118), `wi.getAndUpdate(INCR_INDEX)` (119), `array.set(index, t)` (120, volatile store into an
`AtomicReferenceArray`), `return true` (123).
`poll` (lines 147–161): `array.get(ri)` (148), `null` → return (149–150), `size.getAndUpdate(DECR)` (151), then
`array.set(ri, null)` (156) and `ri=advance(ri)` (157).
On a full buffer `wi == ri`. Between lines 151 and 156 a producer passes line 118 (size is now below capacity), gets
index `ri` at line 119 and writes its element at line 120; line 156 then clears that slot.
Afterwards `size` counts the erased slot, `wi - ri == size` still holds, so the erased slot stays inside the counted
range: the consumer stops at it (`poll` returns `null` at 149–150, `drainTo` breaks at 178–179) and producers can only
fill the remaining slots until `size == capacity` (`offer` returns `false`, line 125). Only `clear()` (133–139) repairs
it. `drainTo` uses the safe order (clear at 180, decrement at 187). All accesses are atomic or volatile except `ri`,
which only the consumer touches; no memory-model step is needed. The agent's explanation is correct.

**Contract.** Class Javadoc: "MPSC queue, based on a ring buffer implementation" (line 16); "The single consumer tries
to remove size elements (drainTo() or poll()) ... It then decrements size by the number of removed elements (N for
drainTo() and 1 for a successful poll())" (lines 24–26) — `poll` decrements before it removes. The class
`implements BlockingQueue<T>` (line 42); `BlockingQueue.offer`: "@return {@code true} if the element was added to this
queue, else {@code false}" (jdk17u `BlockingQueue.java:209`, copy in `upstream/`). The test respects the threading
contract: `poll` is in the non-parallel group `consumer`, `offer` runs on any thread, as line 29 ("designed for a single
consumer") allows. A queue that drops an element after `offer` returned `true` and then never delivers or accepts
again violates the evident contract of any queue.

**Checker artefacts.** None: the failing execution is a plain interleaving under `classic`; no relaxed-memory step, no
JDK-internal read, no reflection/records/clones. The `[WARN] Failed to get object field offset for field arg$1` lines
concern the final `capacity` captured by the `INCR`/`INCR_INDEX` lambdas (lines 69–70) and cannot affect the result.
The independent real-thread test below removes Lincheck from the evidence entirely.

**Evidence.**
- `classic` re-run of the agent's minimized test: FAIL with exactly the agent's results
  (`offer(1)`, `offer(2)`; `poll(): 1` ‖ `offer(3): true`; then `poll(): 2`, `poll(): null`, `offer(4): true`,
  `poll(): null`, `offer(5): false`), log `out/verify-logs/FindingRingBufferLostOfferTest.classic.log`. The trace
  switches to T2 right after `size.getAndUpdate` at line 151 and resumes T1 at `array[0].set(null)` at line 156.
- New `tests/VerifyRingBufferRealThreadsTest.kt` (verifier's): two producer threads `offer` and one consumer thread
  `poll` as fast as they can; plain JUnit, no Lincheck (no agent attach in the log). After all threads are joined the
  buffer must satisfy "size > 0 ⇒ poll() != null". Result (`out/verify-logs/VerifyRingBufferRealThreadsTest.realThreads.log`):
  - capacity 1: `accepted=3 received=2`, quiescent `size=1 contents=[null] pollable=0 offer_after=false`;
  - capacity 16: `accepted=32 received=16`, quiescent `size=16`, 6 of the 16 counted slots `null`, 10 elements that
    can never be polled, `offer_after=false`.
  Both runs stalled within the first 100 ms (each ended at the 2-second no-progress limit, 2.1 s after start).
  The only code that writes `null` into a slot is `poll` line 156, `drainTo` line 180 and `clear`; the test calls only
  `poll`, so every null counted slot is an element erased by line 156.

**Upstream.** Maven Central's newest release is 5.5.8.Final (the tested one). `poll()` is unchanged on `master`
(lines 154–168 of the file fetched 2026-12-08) and on `5.5.x` (lines 147–161); the file's last commits on master are
JGRP-3039 (2026-09-02) and earlier feature work. JIRA (now `redhat.atlassian.net`), JQL
`project=JGRP AND text ~ "ConcurrentBlockingRingBuffer"`: JGRP-2679, 2900, 2913, 2924, 2927, 2928 — all feature work.
JGRP-2960 (PerDestinationBundler leave race, fixed 5.4.13/5.5.3) and JGRP-3008 (PerDestinationBundler spin on removal of
a node, fixed 5.5.6) have other causes (read their descriptions). Not found.

**Severity: critical.** The reproducer shows an accepted element lost and the queue permanently stuck: `poll` never
returns an element again and every `offer` fails. In `TransferQueueBundler` (`bundler_type="transfer-queue"`, created
at `TransferQueueBundler.java:56` when `use_ringbuffer=true`, `BaseBundler.java:72`) the sender thread's `take()`
(line 105) then spins (`ConcurrentBlockingRingBuffer.java:215–222`: `poll` null, `size != 0`, no wait) and `send`
drops every later message (`TransferQueueBundler.java:97–98`). Also reachable through `PerDestinationBundler` with
`use_single_sender_thread=false` (`take()`, `PerDestinationBundler.java:225`) and `ReliableMulticast`'s
`become_server_queue` (`offer` at line 700, `poll` at line 973). The default configuration
(`bundler_type="per-destination"`, `TPConfig.java:121`, single sender thread, `BaseBundler.java:77`) only uses
`drainTo` and is not affected.

**Explanation and story.** `explanations/F1.md` checked line by line against the source and the log; added the
real-thread result to the brief and to the last paragraph, added the bundler-thread spin and the default bundler
(`TPConfig.java:121`, `BaseBundler.java:77`). `stories/F1.json` values match the `classic` log; `--check-story`:
9 steps, 0 problems.

## F2. `ConcurrentBlockingRingBuffer`: `poll()` returns `null` while another `offer()` is in flight, `offer()` returns `false` during a concurrent `drainTo()`

- MPSC trace (`out/logs/ConcurrentBlockingRingBufferTest.classic.log`): T2's `offer(5)` has claimed `size` and slot 0
  (lines 117, 119) but not written (120); T1's `offer(5)` writes slot 1; T1's `poll` reads slot 0 = `null` (148–150).
  Documented: "the consumer saw array[1]=null, array[2]=null, array[3]=el3 (written by P3). The consumer therefore
  returns on the first element because it is null, but continues looping because size=3" (lines 34–36).
- SPSC trace (`out/logs/ConcurrentBlockingRingBufferSpscTest.classic.log`): `drainTo` reads `size` 1 (175), clears
  slot 0 (180); T2's two offers see `size` 1 then 2 (117), the second returns `false`; `drainTo` then lowers `size`
  2 → 1 (187). Final state consistent (slot 1 = 5, `size` 1): nothing lost. This is the order the Javadoc documents
  ("It then decrements size by the number of removed elements", lines 25–26), and no exact "false only when full"
  promise exists (addendum B4). This order is also what keeps `drainTo` free of F1.
- Verdict BY-DESIGN. Not re-run.

## F3. `ConcurrentLinkedBlockingQueue` is not linearizable

- `sc`/`jmm` trace: `drainTo` is a loop of `poll()` (`ConcurrentLinkedBlockingQueue.java:157–163`), so a concurrent
  `offer` joins the same drain ([6, 5, 6] from a capacity-2 queue).
- `classic` trace (`out/logs/ConcurrentLinkedBlockingQueueTest.classic.log`): T2's `offer` raises `size` (line 81) and
  is preempted inside `ConcurrentLinkedQueue.offer` (line 83) before linking; T1's `offer(5)` sees `size` 2 and returns
  `false`; T1 polls and offers 6, which is linked before T2's 5. The only anomaly is the transient "full".
- `size` is raised before linking and lowered after unlinking (lines 81, 109–111), so it never undercounts and never
  drifts; no element is lost. JGroups promises only "Designed for multiple producers, but only a single consumer"
  (lines 17–18). The `BlockingQueue` "achieve their effects atomically" sentence (jdk17u `BlockingQueue.java:107–108`)
  is not honoured by the JDK's own `LinkedTransferQueue.drainTo` either (a `poll()` loop, jdk17u
  `LinkedTransferQueue.java:1308–1316`). Verdict BY-DESIGN. Not re-run.

## Runs made by the verifier

5 `hunt-*` calls, no jcstress, no herd:

1. `bin/hunt-compile repos/jgroups repos/jgroups/tests/VerifyRingBufferRealThreadsTest.kt` — compile error
   (`size()` must be the Kotlin property `size`).
2. Same — same error (printed in full).
3. Same after the fix — compiled (only this file; the agent's classes untouched).
4. `HUNT_LOG_DIR=repos/jgroups/out/verify-logs bin/hunt-run repos/jgroups VerifyRingBufferRealThreadsTest realThreads 120`
   — `status=FAIL millis=4519`.
5. `HUNT_LOG_DIR=repos/jgroups/out/verify-logs bin/hunt-run repos/jgroups FindingRingBufferLostOfferTest classic 120`
   — `status=FAIL millis=3527`.
