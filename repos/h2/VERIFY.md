# h2database/h2database — verification of the second run (com.h2database:h2:2.5.252, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `CacheLongKeyLIRS`: a `put`/`remove` racing a segment resize goes into the discarded segment (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 158–184, 204–215, 654–704; contract (class Javadoc, `remove` Javadoc, MVStore docs); H2 use of the cache (`FileStore`, `FilePathCache`); re-ran `classic` of the agent's test (FAIL, lost put), and wrote and ran two `classic` tests of my own: lost remove (FAIL) and lost overwrite (FAIL); upstream |
| F2 `peek` throws `NullPointerException` while `get` makes the entry resident (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 127–130, 722–786, 1181–1183; contract; re-ran `classic` (FAIL, same trace); H2 callers of `peek`; upstream |
| F3 `peek` throws `NullPointerException` while `put` evicts the entry, relaxed memory only (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source lines 897–915, 1181–1183; jmm graph against addendum §B1/§B3; AArch64 litmus checked against HotSpot jdk17u (allocation barrier, G1 post-write barrier, constructor-exit barrier); 2 extra litmus tests of my own; re-ran `jmm` (FAIL) and `sc` (PASS) |
| F4 `peek` of a key being added throws NPE under the JMM (JMM-SPEC-ONLY) | **SPEC-ONLY** | jmm graph (`value`/`reference` read from the `Alloc`); HotSpot constructor-exit barrier (interpreter and C2); herd re-run (JAM21 Sometimes, Arm Never) |
| F5 `get`/`peek` miss a resident key while `put` overwrites it (BY-DESIGN) | **BY-DESIGN** (agreed, judgment call) | Source lines 799–834, 974–981; logs of the random test; documentation quotes; H2 caller behaviour on a miss |
| WRONG-TEST: first version of `FindingLirsPeekEvictNpeTest` (logs in `out/logs/wrong-test-v1/`) | not a candidate | No candidate relies on those logs. F3 cites `out/logs/FindingLirsPeekEvictNpeTest.{jmm,sc}.log` from the fixed test (NPE result; `sc` PASS, the v1 `sc` FAILed with `peek(2): null`), and my re-runs of the current test reproduce both |

All five candidates are about `org.h2.mvstore.cache.CacheLongKeyLIRS`; `sources/` is identical to `master`
(`h2/src/main/org/h2/mvstore/cache/CacheLongKeyLIRS.java`, fetched with a GET request), and 2.5.252 is the newest release
(2026-09-24).

Contract common to all candidates:
- `CacheLongKeyLIRS.java:21`: "This implementation is multi-threading safe and supports concurrent access."
- `CacheLongKeyLIRS.java:40-41`: "Write access and moving entries to the top of the stack is synchronized per
  segment." (implementation note: reads are not synchronized; no method is documented as not thread-safe or
  approximate — the only "approximation" in the Javadoc, lines 28–33, is about the LIRS replacement policy).
- MVStore documentation, `h2/src/docsrc/html/mvstore.html` ("Concurrent Operations and Caching",
  https://h2database.com/html/mvstore.html#caching): "Concurrent reads from the page cache, as well as concurrent reads
  from the file system are supported." and "The page cache is a concurrent LIRS cache, which should be resistant against
  scan operations."
- `MVStore.java:2099-2100` (`Builder.cacheConcurrency`): "Set the read cache concurrency. The default is 16, meaning 16
  segments are used."

How H2 uses the class: `FileStore` holds the page cache (`FileStore.java:160`, 16 segments by default) and the chunk
table-of-contents cache `chunksToC` (`:167`). `readPage` (`:2018-2047`) runs on any reader thread without the store
lock: `cache.get` (`:2126`) and, on a miss, `cachePage` → `cache.put` (`:1717`, `:2038`); page serialization also puts
(`:2199`, `:2203`). `dropUnusedChunks` (`:682-722`, under the store lock only) calls `cache.remove(pagePos)` for every page
of a freed chunk (`:703`) and `chunksToC.remove` (`:1767`). So the page cache is written concurrently in practice.
`FilePathCache.FileCache` calls its cache only from `synchronized` methods (`FilePathCache.java:90, 133, 140, 146`).
No H2 code calls `peek`, `values`, `getMap`, `containsValue` or `entrySet` (grep over `sources/`).

## F1. `CacheLongKeyLIRS`: a `put` or `remove` that races with a segment resize goes into the discarded segment and is lost

**Source.** Confirmed as the agent describes it. `put` and `remove` read `segments[segmentIndex]` without a lock
(`CacheLongKeyLIRS.java:160`, `:207`), lock that segment (`:164`, `:211`) and call `resizeIfNeeded` (`:165`, `:212`).
`resizeIfNeeded` (`:170-184`) asks the *stale* segment `getNewMapLen()` (`:171`); the stale segment is never modified by
the resize (the copy constructor `:654-686` creates new `Entry` objects with `new Entry<>(s)` and only reads the old
segment), so it still reports the resize. `segments[segmentIndex]` is then the new segment (`:177`), `s != s2` (`:178`),
and the method returns `s` (`:183`), the stale segment, into which the caller writes (`:166`, `:213`). Readers and later
writers use `segments[...]` (`:253`, `:160`, `:207`) and never see the write. Nothing is corrupted (the two segments
share no `Entry`), the update is just lost. Resizes happen at every doubling while a segment grows (`:696`, segments
start at 8 buckets, `:90`) and when it shrinks (`:699`).

**Contract and severity.** A lost insert of a new key alone would not be a violation — a cache may drop an entry at
any time (it evicts on its own). But the same race loses a `remove` and an overwriting `put`, which return as if they
had taken effect while the old entry stays readable for good (until evicted or written again):
- `remove`, `:198-199`: "Remove an entry. Both resident and non-resident entries can be removed." — after
  `remove(2)` returned 2, `peek(2)` returns 2.
- `put`, `:144`: "Add an entry to the cache." — after `put(2, 20)` returned 2, `peek(2)` returns the replaced value 2.

Severity **high**: an update (a remove or a replacement) is lost and the cache keeps serving the removed/replaced
value. Not critical, because H2 itself does not get wrong data from it in practice: the page cache maps page
positions to immutable pages (no overwrite with a different value), and a lost `remove` in `dropUnusedChunks` leaves a
page of a freed chunk cached (memory until LIRS evicts it). Such a page could only be served again if a new page got
the same position, i.e. after the 26-bit chunk id wraps around (`Chunk.java:31`, `FileStore.java:827`); a lost
`chunksToC.remove` is the same. A lost `put` costs one more file read. Not demonstrated in H2 itself.

**Evidence (no relaxed memory involved).**
- Agent's `FindingLirsResizeLostUpdateTest` (`put(10,10) ‖ remove(2)`, then `peek(10)`, `peek(2)`): `classic` FAIL on
  re-run, `put(10, 10): null | remove(2): 2`, then `peek(10): null` (lost put) — same trace as the agent's log
  (switch inside T2's copy, T1 reads S1 at `:160`, blocks at `:164`, gets S1 back at `:183`).
  The agent's `sc`/`jmm` logs show the lost remove (`peek(2): 2`).
- `tests/VerifyLirsResizeLostRemoveTest.kt` (mine; same scenario, only `peek(2)` afterwards): `classic` FAIL,
  `put(10, 10): null | remove(2): 2`, then `peek(2): 2`. Trace: T2 reads S1 (`:207`), switch; T1 reads S1 (`:160`), locks
  it, resizes (`:171`, `:177`, `:180`), stores S2 (`:181`), puts 10 into S2 (`:166`), unlocks; T2 locks S1 (`:211`),
  `getNewMapLen()` 16, reads S2 (`:177`), `Segment#1.remove(2): 2` (`:213`); `peek(2)` reads S2 (`:253`) and finds 2.
- `tests/VerifyLirsResizeStaleOverwriteTest.kt` (mine; `put(2,20) ‖ put(10,10)`, then `peek(2)`): `classic` FAIL,
  `put(2, 20): 2 | put(10, 10): null`, then `peek(2): 2`; `Segment#1.put(2, …, 20, 16): 2` at `:166` after
  `Array<Segment>#1[0] ➜ Segment#2` at `:177`.

**Checker artefacts.** None: plain interleavings under the classic checker; the cache is created in the test
constructor; no static state is involved (the warm-up only loads classes).

**Upstream.** Not found: GitHub issue/PR search (`CacheLongKeyLIRS`, `resizeIfNeeded`, `LIRS concurrent`) lists 14
items, none about it; open PR #3069 (2021, "CacheLongKeyLIRS concurrency improvements") is an unmerged performance
rewrite; #4068 (IllegalMonitorStateException in `CacheLongKeyLIRS.put`) was attributed to the Excelsior JET VM. `master`
is unchanged.

**Explanation and story.** Rewritten around the lost remove (the stronger violation) with the values of
`verify-logs/VerifyLirsResizeLostRemoveTest.classic.log`; the lost put and the lost overwrite are mentioned; an
"effect on H2" section was added. `--check-story`: 9 steps, 0 problems.

## F2. `CacheLongKeyLIRS.peek` throws `NullPointerException` while a concurrent `get` makes a non-resident entry resident

**Source.** Confirmed. `peek` (`:127-130`) finds the entry without a lock (`:974-981`) and calls `Entry.getValue()`,
`return value == null ? reference.get() : value;` (`:1182`): plain loads of the plain fields `value` (`:1110`) and
`reference` (`:1115`). `get` → `Segment.get` (`:722-733`, `synchronized`) → `access` (`:741-786`): for a cold entry whose
value is still reachable, `e.value = v; e.reference = null;` (`:762-763`). `peek` reading `value` before `:762` and
`reference` after `:763` dereferences `null`.

**Contract.** `:21` (above) and the `peek` Javadoc, `:121-125`: "Get the value for the given key if the entry is cached.
This method does not modify the internal state. … @return the value, or null if there is no resident entry". Neither
the class nor the method allows an exception. `values()`, `getMap()`, `containsValue()`, `entrySet()` call `peek`
(`:440-484`, `:324-326`).

**Evidence.** `classic` re-run FAIL: `peek(2): NullPointerException | get(2): 2`; trace `value ➜ null` (`:1182`), switch,
T2 runs `get` (`Entry#1.value = 2` at `:762`, `Entry#1.reference = null` at `:763`), T1 `reference ➜ null`,
`WeakReference.get()` throws (`Cannot invoke "java.lang.ref.WeakReference.get()" because "<local10>" is null at
CacheLongKeyLIRS$Entry.getValue(CacheLongKeyLIRS.java:1182)`). The weakly referenced value is `Integer` 2 from the
`Integer` cache, so GC cannot interfere. No §B3 shape.

**Severity: high** — `peek`, a public read operation of the cache, throws. H2's own code never calls `peek` or the
methods built on it (its `get` reads the fields under the segment lock, `:723`), so H2 itself is not affected; other
users of the public class are.

**Upstream.** Not found (search for `CacheLongKeyLIRS` / `LIRS NullPointerException` / `CacheLongKeyLIRS peek`).

**Explanation and story.** Correct (all lines checked); last paragraph made precise about H2's callers.
`--check-story`: 7 steps, 0 problems.

## F3. `CacheLongKeyLIRS.peek` throws `NullPointerException` while a concurrent `put` evicts the entry (relaxed memory only)

**Source.** Confirmed. `evictBlock` (`:897-915`), under the segment lock: `e.reference = new WeakReference<>(e.value);
e.value = null;` (`:909-910`), two plain stores. `peek` → `getValue` (`:1182`) reads `value`, then `reference`, plain,
no lock. Under SC a reader that sees `value == null` from `:910` also sees `:909` (and if the first read of `value` is
non-null, the second read at `:1182` may return `null`, which the Javadoc allows) — `sc` passes.

**Checker artefacts (§B1/§B3).** Re-ran `jmm`: same graph as the agent's — `T0:24 Read Plain Entry#6.value read=null rf:
T1:145` (`:910`), `T0:26 Read Plain Entry#6.reference read=null rf: T-1:0` although `T1:144 Write Plain
Entry#6.reference` (`:909`) precedes `T1:145`; `T1:143 Alloc WeakReference#13` comes before both stores. Two threads
only, reader reads the writer's store directly (no relay, §B1.1); no read-back of an own write (§B1.2); the reader
thread has no lock, CAS or volatile event at all (§B1.3); the failing reads are in `CacheLongKeyLIRS$Entry`, not in a
JDK class (§B1.4); no fences (§B1.5). The entry exists before the scenario but is created in the test constructor;
no static state, records, clones, reflection, `MethodHandle`s or lambdas in the path (§B3).

**HotSpot instructions (jdk17u, fetched with GET).** Writer: the `WeakReference` allocation is followed by the
store-store barrier and its constructor's stores, all *before* `:909`; nothing is allocated between `:909` and `:910`.
Plain stores are `STR`. G1's post-write barrier for the reference store (`g1BarrierSetAssembler_aarch64.cpp`,
`g1_write_barrier_post`: cross-region, non-null, card not young → `membar(Assembler::StoreLoad)`) may put a `DMB ISH`
between the two stores; with Serial/Parallel GC, or a young card, nothing does. Reader: `LDR value`, a branch on null,
`LDR reference` — a control dependency only, which does not order loads on Arm. The agent's litmus files encode exactly
this. I added `herd/LirsEvictPeek-verify.litmus` (allocation barrier `DMB ISHST` before both stores plus the G1 `DMB
ISH` between them: the strongest writer HotSpot emits) and a control test `herd/LirsEvictPeek-verify-ctrlisb.litmus`
(same, reader with `ISB` after the branch, not HotSpot code).

**herd results (re-run).** `LirsEvictPeek.java.litmus` JAM21 **Sometimes**; `LirsEvictPeek.litmus` (no barrier) Arm
**Sometimes**; `LirsEvictPeek-g1.litmus` (DMB ISH) Arm **Sometimes**; `LirsEvictPeek-verify.litmus` (DMB ISHST + DMB ISH)
Arm **Sometimes**; control `LirsEvictPeek-verify-ctrlisb.litmus` **Never** — the outcome comes from the reader's
unordered loads, which HotSpot does not order. x86-TSO forbids the outcome (both orders kept), so not observable on
x86 hardware; no jcstress (not store buffering).

**Contract.** As F2: `:21`; `peek` `@return the value, or null if there is no resident entry` (`:125`) — `null` would
be fine here, an exception is not.

**Severity: high** — same effect as F2 (`peek` throws). Same line and same missing null check as F2: one fix
(read `reference` into a local, return `null` if it is `null`) removes both. The lead may merge F2 and F3.

**Upstream.** Not found.

**Explanation and story.** Correct; added the "same line as F2" paragraph and the G1 remark; the story's eviction
step now cites `:906-909` (the memory is subtracted at `:907`). `--check-story`: 9 steps, 0 problems.

## F4. `CacheLongKeyLIRS.peek` of a key being added can throw `NullPointerException` under the JMM

**SPEC-ONLY, agreed.** The agent's `jmm` graph: `Entry#6.value read=null rf: T0:31` and `Entry#6.reference read=null
rf: T0:31` (`T0:31 Alloc Entry#6`), `key` read from the constructor; `Freeze Entry#6.key, Entry#6.memory`; publication
`Entry[]#5[0] = Entry#6` at `:814`. JLS §17.5 covers only the final fields, so JAM21 allows it (herd re-run:
`LirsNewEntryPeek.java.litmus` **Sometimes**). HotSpot ends the constructor of `Entry` (it writes the final fields `key`
and `memory`, `:1159-1160`, then `value`, `:1161`) with a store-store barrier in every tier: interpreter
`TemplateTable::_return` ("Issue a StoreStore barrier after all stores but before return from any constructor for any
class with a final field", `templateTable_aarch64.cpp:2202-2206`, jdk17u) and C2 `Parse::do_exits` (barrier when the
constructor wrote a final). The reader loads `value` through an address dependency on the loaded entry. herd re-run:
`LirsNewEntryPeek.litmus` (STR; DMB ISHST; STR ‖ LDR; addr-dep LDR) Arm **Never**; `LirsNewEntryPeek-nobarrier.litmus`
**Sometimes** only without the barrier. x86 forbids it too. Not a bug in practice, not a checker error.

## F5. `CacheLongKeyLIRS.get`/`peek` miss a resident key while `put` overwrites it

**BY-DESIGN, agreed (judgment call).** All three checkers report `put(3, 4): null` then `get(3): null ‖ put(3, 2): 4`
(`out/logs/CacheLongKeyLIRSTest.{classic,sc,jmm}.log`). Source: `Segment.put` of an existing key unlinks the old entry
(`remove(key, hash)`, `:803-806`) before it links the new one (`:811-814`); the classic trace shows `get`'s lock-free
`find` (`:974-981`) running in between, then blocking on the segment lock with `e == null`. The outcome is a transient
false miss, never a wrong value. Quotes: "Write access and moving entries to the top of the stack is synchronized per
segment." (`:40-41`: reads are not), "It is meant to cache objects that are relatively costly to acquire" (`:18-19`)
and "the cache will try to use at most the specified amount of memory" (`:24-25`): a client must treat every
`get` as possibly missing and reload, as `FileStore.readPage` does (`:2024-2038`). No sentence promises that a key
present in the cache is always found; read literally, `get`'s "@return the value, or null if there is no resident
entry" (`:243`) is violated, so the lead may judge otherwise. Effect on H2: one redundant page read.

## Runs made

All with `HUNT_LOG_DIR=repos/h2/out/verify-logs`, JDK 17; 7 `hunt-*` calls of 10, no jcstress; `hunt-herd` on all 8
litmus files.

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile repos/h2 tests/VerifyLirsResizeLostRemoveTest.kt tests/VerifyLirsResizeStaleOverwriteTest.kt` | compiled 2 files | — |
| 2 | `hunt-run FindingLirsResizeLostUpdateTest classic 120` | FAIL (lost put) | `out/verify-logs/FindingLirsResizeLostUpdateTest.classic.log` |
| 3 | `hunt-run VerifyLirsResizeLostRemoveTest classic 120` | FAIL (lost remove) | `out/verify-logs/VerifyLirsResizeLostRemoveTest.classic.log` |
| 4 | `hunt-run VerifyLirsResizeStaleOverwriteTest classic 120` | FAIL (lost overwrite) | `out/verify-logs/VerifyLirsResizeStaleOverwriteTest.classic.log` |
| 5 | `hunt-run FindingLirsPeekPromoteNpeTest classic 120` | FAIL (NPE) | `out/verify-logs/FindingLirsPeekPromoteNpeTest.classic.log` |
| 6 | `hunt-run FindingLirsPeekEvictNpeTest jmm 120` | FAIL (NPE) | `out/verify-logs/FindingLirsPeekEvictNpeTest.jmm.log` |
| 7 | `hunt-run FindingLirsPeekEvictNpeTest sc 120` | PASS | `out/verify-logs/FindingLirsPeekEvictNpeTest.sc.log` |
| — | `hunt-herd` × 8 (6 agent files + 2 of mine) | as listed under F3/F4 | — |
