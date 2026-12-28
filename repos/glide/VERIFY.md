# Verification — bumptech/glide 5.0.10 (`sqljournaldiskcache`, `cronet-integration`, `glide`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `JournaledLruDiskCache`/`EntryCache`: `clear()` during a `put` drops the locked entry; the put and the next `get` throw `NullPointerException` (BUG-SC) | REAL-BUG (BUG-SC, critical) | replay in `tests/EntryCacheSupport.kt` checked call by call against `JournaledLruDiskCache.java`; how `clear()` is reached; `classic` re-run FAIL; new 3-thread test: a `get` waiting on the dropped entry hangs for good (`classic` FAIL, `get(3): <hung>`); contract; upstream |
| F2 `JournaledLruDiskCache.get` ‖ `get`: the second sees `PRESENT` but `file == null` and returns `null` for an existing file (BUG-JMM-WEAK, medium confidence) | REAL-BUG (BUG-JMM-WEAK, medium) | source lines and access modes; execution graph; `jmm` re-run FAIL; **`sc` pass obtained**: exhaustive on a line-for-line copy of `EntryCache` (1,819 executions), 381 executions of the real `EntryCache` without the outcome; `classic` PASS (1,000 invocations); herd7: JAM21 and Arm `Sometimes`, volatile controls `Never` under both, two more Arm variants `Sometimes`; ART |
| F3 `ChromiumRequestSerializer`: cancel during the unlocked notification loop; the loop throws and the other listener is never told (BUG-SC) | REAL-BUG (BUG-SC, high) | source; Cronet fake against Cronet's callback contract; `classic` re-run FAIL; `classic` re-run of the guarded test, scenario 2: L1 never told with the exception dropped as `GlideExecutor` drops it; `master` read: closed only by two newer opt-in options |
| F4 `ChromiumRequestSerializer` (default options): a late cancel marks the pooled `Job` cancelled; the next load reusing it is cancelled at start (BUG-SC) | REAL-BUG (BUG-SC, high) | source; `classic` re-run FAIL; the guarded test's scenario 1 passes under `classic` (`guardActiveJobEviction` prevents it); PR #5808 |
| G1 `super.hashCode()` → `StackOverflowError` (tool gap, presented as new) | genuine Lincheck defect, new | `ConstantHashCodeTransformer.kt:40-46` and `Injections.java:1058-1059` read; reproducer re-run (`classic` FAIL, `StackOverflowError`); not in `data/lincheck-issues.json` (L31 is another bug of the same function); unchanged on Lincheck `master` |
| G3 `getEnclosingClass` loads classes the program never loads → `NoClassDefFoundError` (tool gap, presented as new) | genuine Lincheck defect, new (minor) | `LincheckInstrumentation.kt:704-741` read; new reproducer `tests/ToolGapEnclosingClassTest.kt`: plain run fine, `classic` FAIL with `NoClassDefFoundError` from `Class.getEnclosingClass` at line 735 |
| G2 `sc`/`classic` too slow on two `get`s (L26) | L26, not re-run | — (the `sc` timings below confirm it: about 200 ms per execution of the real `EntryCache` path) |

All line numbers are from the 5.0.10 sources jars in `sources/` unless a file says otherwise. `master` is still at the
pinned commit `18cc84c71c338573c194d990c49d511ebc0d0d94` (REST API, 2026-12-09), and 5.0.10 is still the newest
release of `sqljournaldiskcache` and `cronet-integration` (`maven-metadata.xml`).

Stubs (`java-src/android/`): none of them is on the path of F1–F4. `EntryCache` uses only `androidx.collection.ArrayMap`
(the real `collection-jvm` jar) and Glide's `LruCache`. The Cronet tests reach `Log.isLoggable` (stub: `false`, which
only skips logging) and `Uri.encode` through `GlideUrl.toStringUrl` (stub: identity; the url is only a map key and a
string for the fake request).

## F1. `clear()` during a `put` drops the locked entry: the put and the next `get` throw, and a `get` waiting on the dropped entry waits forever

**The replay.** `JournaledLruDiskCache` needs SQLite and a `Looper`, so `tests/EntryCacheSupport.kt` replays what it
does to `EntryCache`. Checked against `JournaledLruDiskCache.java`:

- `doGet` = `get`, lines 232-256: `entries.get` (232), `acquireReadLock` (233), `isStateKnown`/`isPresent`/`getFile`
  (235-236), `getCacheFile` + `exists` (238-239), `setPresent` / `setNotPresent` (240, 243), `releaseReadLock` (255).
  Left out: `openIfNotOpen` (230) and `journal.get` (248), which do not touch `EntryCache`.
- `doPut` = `GlideJournaledLruDiskCacheWrapper.put` (lines 77-87) with a writer that succeeds: `beginPut`
  `entries.get(key).acquireWriteLock()` (297-298), `exists(permanentFile)` → `null` (301-302) or the temp file (305);
  `commitPut` `rename` (356) + `entries.get(key).setPresent` (362-363); `abortPutIfNotCommitted`: after a rename the
  temp file is gone, so `delete(temp)` is false (393) and only the `finally` runs, `entries.get(key).releaseWriteLock()`
  (399-400). Left out: `openIfNotOpen`, `verifyCanaryOrClear` (295-296, canary present), the journal calls.
- `doClear` = `clear()`, lines 182 and 185 (`deleteAll`, `entries.clear()`). Left out: `journal.clear()`,
  `isOpen = false` / `openIfNotOpen()` / `touchCanaryFile()` (183-187). The real `clear()` is `synchronized`, but
  `get`, `beginPut` and `abortPutIfNotCommitted` take that monitor only inside `openIfNotOpen` while `isOpen` is false
  and inside `verifyCanaryOrClear` when the canary is missing, so nothing orders them against `clear()`.
- The disk is a synchronized set of names: each `FileSystem` call is one system call.

The replay is faithful for these calls. The race needs only the lookups at 297 and 399 (`beginPut` and
`abortPutIfNotCommitted` look the entry up twice, with no lock in between) and `EntryCache.clear()`
(`EntryCache.java:17-20`, which empties both maps, locked entries included).

**Source of the failure** (`EntryCache.java`): `lockCount` is changed under the entry's monitor (105-119); a fresh lock
is made at 0 → 1 (109) and dropped at 1 → 0 (117); `releaseWriteLock` reads the lock field (100), calls
`maybeSetInactive` (101), then `lock.writeLock().unlock()` (102). After `clear()`, thread 1's second lookup (399) gets
the entry E2 that thread 2's `put` created and released (count 0, lock `null`): count → -1, `NullPointerException` at
102. The next `get` raises the count to 0, which makes no lock (106-110): `NullPointerException` at 85. E1 is never
unlocked.

**Evidence.** `classic` re-run FAIL (`verify-logs/...FindingEntryCacheClearTest.classic.log`): `put(3):
NullPointerException` (`EntryCache.java:102`) ‖ `clear(): void`, `put(3): true`; post `get(3): NullPointerException`
(`EntryCache.java:85`) — the same interleaving as the agent's log. Monitors and locks only: an interleaving bug, also
under `sc`/`jmm` (agent's logs).
New: `tests/VerifyEntryCacheClearHangTest.kt` adds a third thread, `get(3)`, and swallows the exceptions so that only a
hang can fail. `classic` FAIL (`verify-logs/...VerifyEntryCacheClearHangTest.classic.log`): `put(3): void`,
`clear(): void`, `put(3): void`, `get(3): <hung>`. The trace: thread 1 takes E1's write lock; thread 3's `entries.get`
returns E1 and its read lock waits (`tryAcquireShared(1): -1`); thread 2 clears and puts; thread 1 releases E2
(`Entry#2.releaseWriteLock(): threw NullPointerException`) and finishes; thread 3 waits with every other thread done.
That is a real hang, not the classic checker's false-hang pattern of `GUIDE-RUN3.md` §6: the lock holder has finished
and the lock is never released (`loopBound` was raised to 300).

**How `clear()` is reached.** `Glide.clearDiskCache()` (public, "should always be called on a background thread",
`Glide.java:493-503`) → `Engine.clearDiskCache()` (`Engine.java:478-479`) → `GlideJournaledLruDiskCacheWrapper.clear()`
(97-99) → `JournaledLruDiskCache.clear()`. And without any app call: `beginPut` runs `verifyCanaryOrClear()` (296), which
calls `clear()` when the canary file is gone (141-155), i.e. after the system or the user wiped the cache directory;
thread 2's `clear(); put(3)` is then one single `beginPut` of another load. Glide reaches the cache from its disk-cache
executor (one thread by default, `GlideExecutor.java:46, 82-85`) and from source-executor threads
(`SourceGenerator.cacheData`, lines 140-141 and 156). The exception is not caught by the wrapper (lines 71-87);
`DecodeJob.run` fails the load unless it is in its encode stage (`DecodeJob.java:274-291`).

**Contract.** `JournaledLruDiskCache.java:26`: "This class is thread safe and may be accessed from multiple threads
simultaneously." `EntryCache.java:9-11`: "each entry contains a read/write lock used to guarantee state and entries that
are currently locked are guaranteed not to be evicted." `clear()` (174-176) allows only that "In progress writes may
still complete and/or leave behind partial data", and the class's "Operations are not guaranteed and will silently
fail" (line 20) does not cover an exception or a hang.

**Severity: critical** — the reproducer shows a permanent hang (a `get` blocked on a lock nobody will release); without
the third thread, `put` and the next `get` throw (high).

**Upstream.** Not found: issue/PR search `repo:bumptech/glide` for `JournaledLruDiskCache` (only #5457, logging),
`EntryCache` (none), `sqljournaldiskcache` (build PRs), `releaseWriteLock` (none). Code identical on `master`.

## F2. Two concurrent `get`s of a new entry: the second sees `PRESENT` but `file == null` and returns `null` for an existing file

**Source.** `get` writes the entry's state while holding only the read lock (`JournaledLruDiskCache.java:233-246`).
`setPresent` (`EntryCache.java:70-73`) writes `file` (71) then `state` (72), plain fields (50-51). The other reader
reads `state` (63 via 235, 67 via 236) and then `file` (59). Read-lock acquisition is a CAS on the AQS state; thread 2's
CAS reading thread 1's orders what thread 1 did *before* its acquire, not its two writes after it. The entry monitors do
not help either: thread 2's `maybeSetActive` (lockCount 1 → 2) precedes thread 1's `maybeSetInactive`.
The agent's graph and my `jmm` re-run (`verify-logs/...FindingEntryCacheGetRaceTest.jmm.log`, FAIL in 25 s, the same
graph): `T0:217 Write Plain Entry.file`, `T0:220 Write Plain Entry.state`; thread 2's CAS 65536 → 131072 (`T1:49`) reads
`T0:187`; `T1:70`/`T1:74` read `state` from `T0:220`; `T1:78` reads `file = null` from `T0:36` (the initial write).
The `state` coherence chain `T0:187 → T1:49 → T1:218 → T0:248` is a valid RMW chain (no atomicity violation).
Message passing over plain fields; no relayed visibility, no read-back, no JDK-internal racing read (the racing reads are
in `EntryCache`), no unmodelled fence.

**`sc` pass (the guide's condition).** `tests/VerifyEntryCacheGetRaceTest.kt`:
- `reduced`: `ReducedEntryCache` is `EntryCache.java` with the `ArrayMap`/`LruCache` replaced by one slot each (one key);
  `Entry` is copied line for line (same lock, monitors, `lockCount`, plain `state`/`file`); `reducedGet` is `get` lines
  232-256. `explore(SC)`: **exhausted, 1,819 consistent executions, all `k2,k2`** (32 s). `explore(JMM)`: `bad outcome
  k2,null` after 79 executions, with the same graph shape (`file` read `null` from the initial write, `state` read
  `PRESENT`). Log `verify-logs/...VerifyEntryCacheGetRaceTest.reduced.log` (PASS).
- `original`: the agent's `classic()` (1,000 invocations) **PASS** (24 s); `explore(SC)` of the same two `get`s on the
  real `EntryCache`: budget 100 → 93 consistent executions, budget 400 → 381, all `k2,k2`, not exhausted (about 200 ms
  per execution, L26); the third budget (1,200) was cut by the 240 s limit, hence `status=TIMEOUT` in
  `verify-logs/...VerifyEntryCacheGetRaceTest.original.log`.
By hand: `setPresent` writes `file` first and nothing else writes `PRESENT` for a new entry, so in every interleaving a
reader that sees `PRESENT` sees the file.

**herd7** (`bin/hunt-herd`, re-run): `herd/EntryCacheGetRace.java.litmus` JAM21 `Sometimes`;
`herd/EntryCacheGetRace.litmus` Arm `Sometimes`; control `herd/EntryCacheGetRaceVolatileState.java.litmus` JAM21
`Never`. Checked the Arm file against `herd/README.md` and addendum §B1: CAS as `CASAL`; the `new File` (line 238)
comes after the lock and before both stores, so its `DMB ISHST` is placed correctly and does not order `file` and
`state`; plain `STR`/`LDR`; the reader branches on `state` (no dependency to the `file` load). Added:
`herd/EntryCacheGetRaceVolatileState.litmus` (`STLR`/`LDAR` state) Arm `Never`; `herd/EntryCacheGetRace-dmbish.litmus`
(a full `DMB ISH` between the stores, the worst case of G1's post-write barrier when the entry is in an old region)
`Sometimes`, because the reader's loads are unordered; `herd/EntryCacheGetRace-llsc.litmus` (CAS as `LDAXR`/`STLXR`)
`Sometimes`.

**ART.** Glide runs on Android. ART's optimizing compiler emits plain `str`/`ldr` for plain fields on arm64; its
constructor fences (`dmb ishst` after allocation and at the end of constructors) sit before both stores here; its card
mark for the reference store is a plain byte store with no barrier; its Baker read barrier adds nothing outside GC
marking and, during marking, orders a reference load only after the lock word of the same holder, not after the earlier
`state` load. The CAS of the AQS is `ldaxr`/`stlxr` or `casal`, both covered above. ART does not change the verdict.
x86 (TSO) does not show it; no jcstress (not store buffering).

**Contract.** `JournaledLruDiskCache.java:223`: "Returns a File committed previously for the given key, or null if no
such File exists." `EntryCache.java:9-10`: each entry "contains a read/write lock used to guarantee state".
`JournaledLruDiskCache.java:26`: thread safe. Against it, line 20: "Operations are not guaranteed and will silently fail
in unexpected cases." I read that paragraph (lines 20-24) as being about I/O failures and approximate size, not about
two concurrent `get`s, which the class invites; but it does make the effect mild.

**Severity: medium** — a transient spurious miss of the cache's read method: `get` returns `null` once, the image is
fetched and decoded again, and the entry is correct afterwards.

**Upstream.** Not found (same searches as F1). Code identical on `master`.

## F3. A cancel while the shared Cronet request ends shrinks the listener list under the unlocked notification loop: the loop throws and the other load is never told

**Source.** `notifyFailure`/`notifySuccess` loop over the plain `ArrayList` `listeners` with `size` read once and no
lock (`ChromiumRequestSerializer.java:400-404, 415-418`); their comment (408-414) assumes nobody else can reach the Job
after `jobs.remove`. `cancelRequest` reads the Job under the lock and calls `removeListener` after releasing it
(176-185); `removeListener` changes `listeners` under the lock (266-270), which the loop does not take. Confirmed.

**Cronet fake.** Cronet's `UrlRequest.Callback` (chromium `components/cronet/android/api/.../UrlRequest.java`, fetched):
`onSucceeded`, `onFailed`, `onCanceled` — "Once invoked, no other Callback methods will be invoked"; `cancel()`:
"onCanceled() will be invoked when cancellation is complete … If the request has completed or has not started, calling
cancel() has no effect". `tests/ChromiumSupport.kt` `doFinishOldest` picks the oldest started, unfinished request,
marks it finished and delivers exactly one terminal callback (`onCanceled` if `cancel()` was called, else `onFailed`);
the scenario has one `finish`, so one terminal callback per request. `onFailed` instead of `onSucceeded` only avoids
building response buffers; the success loop (400-404) is the same. The serializer's executor runs the task inline: the
fake merges Cronet's thread with the serializer thread, which does not touch the race (it is between the completion task
and the main-thread cancel). Faithful.

**Evidence.** `classic` re-run FAIL (`verify-logs/...VerifyChromiumRerunTest.classic.log`, first report):
`finish(): IndexOutOfBoundsException` (`Index 1 out of bounds for length 1`, line 416); this run's interleaving removed
L0 before the loop read slot 0, so L1 was told and only the exception shows (`L0:c=0,f=0 L1:c=0,f=1`). The agent's
`classic` log shows the variant where L0 is told first and L1 never (`L0:c=0,f=1 L1:c=0,f=0`).
My `classic` re-run of `ChromiumRequestSerializerGuardedTest` (`guardActiveJobEviction` on, the completion task's
exception dropped as `GlideExecutor` drops it): scenario 2 FAIL with `outcome(): L0:c=0,f=1 L1:c=0,f=0`; the trace
shows `listeners.get(1)` reading size 2, the cancel's `remove`, then slot 1 `null` and a `NullPointerException` at the
call (line 417). An interleaving bug.
Effect in Glide: the executor is a `GlideExecutor` whose default strategy logs (`GlideExecutor.java:371-372, 427-430`);
L1's `ChromiumUrlFetcher` (lines 52-60) never calls its `DataCallback`, so the load never completes; `jobPool.put` (388)
is skipped.

**Contract.** `ChromiumRequestSerializer.java:44-45`: "Subsequent requests for in progress urls do not make new requests
to cronet, but are notified when the existing cronet request completes." `DataFetcher.java:50-51`: "You MUST use the
DataCallback once the request is complete."

**Severity: high** — a completion notification is lost (the load never ends) and the completion task throws.

**Upstream.** Not found (searches `ChromiumRequestSerializer`, `cronet cancel listener`, `cronet IndexOutOfBoundsException`).
On `master` (read, `verify-downloads/master-ChromiumRequestSerializer.java`): PRs #5845 (`setDiscardBuffersOnCancel`) and
#5838 (`setCatchBufferOutOfMemoryError`), merged 2026-12-04/05 after 5.0.10, set `isFinished = true` under the lock at the
start of `onRequestFinished` and make `removeListener` return for a finished Job, which closes this window — the agent's
reading is right. Both options default to `false` and neither PR describes this race; with default options (and with
`guardActiveJobEviction` alone) `master` has the 5.0.10 code paths.

## F4. A late cancel marks the pooled `Job` cancelled, and the next load that reuses it is cancelled at start

**Source.** Confirmed: `cancelRequest` (176-185) reaches the Job after `onRequestFinished` returned it to the pool
(`jobPool.put`, 388; `clearListeners` 442-449 sets `isCancelled = false`); `listeners.remove(L0)` is `false`, the early
return needs `guardActiveJobEviction` (271-273), the list is empty, so `isCancelled = true` (274-275). `JobPool.get`
and `Job.init` do not reset it (461-467, 233-236); `publishRequestOrShouldCancel` returns `true` (256-258) and
`startRequest` cancels the new request (170-171). Cronet then delivers `onCanceled` → `notifyFailure(null)` (371-380).

**Evidence.** `classic` re-run FAIL (second report of `verify-logs/...VerifyChromiumRerunTest.classic.log`):
`cancelA(0): void` ‖ `finish(): failed`; post `startB(2): void`, `stateB(): cancelled` — the same as the agent's. In
every sequential order B's request stays live. My `classic` re-run of `ChromiumRequestSerializerGuardedTest`: scenario 1
(this scenario with the guard) passed its 10,000 invocations before scenario 2 failed, so the opt-in option prevents it.

**Contract.** `ChromiumRequestSerializer.java:39-40` ("A new request is made to cronet if a url is requested and no
cronet request for that url is in progress") and 49-50 (only "cancelling all requests for a url does cancel the cronet
request"); `DataFetcher.java:77-78`: `cancel` "may be called before a load starts or after it finishes."

**Severity: high** — a load nobody cancelled fails (its request is cancelled at start).

**Upstream.** PR #5808 (merged 2026-11-13, in 5.0.10) describes a related race (a delayed `onCanceled` evicting a newer
Job) and adds `setGuardActiveJobEviction`, default `false`; its `!removed` early return also prevents F4. Not reported
as such. Default unchanged on `master`.

## Tool gaps

**G1 — genuine, new.** `ConstantHashCodeTransformer.visitMethodInsn` (`jvm-agent/.../transformers/
ConstantHashCodeTransformer.kt:40-46`) matches every `hashCode()I` call by name and descriptor, whatever the opcode, and
replaces it by `invokestatic Injections.hashCodeDeterministic`, which calls `obj.hashCode()` virtually
(`bootstrap/src/sun/nio/ch/lincheck/Injections.java:1058-1059`). An `invokespecial` of `super.hashCode()` thus calls
the override itself. `tests/ToolGapSuperHashCodeTest.kt` (expected `hash() = 43`): `classic` FAIL, "Wow! You've caught a
bug in Lincheck", `StackOverflowError` alternating `Injections.hashCodeDeterministic` and `SuperHashDerived.hashCode`
(`verify-logs/ToolGapSuperHashCodeTest.classic.log`; the agent's logs show the same under `sc` and `jmm`). Not in
`data/lincheck-issues.json`; L31 is a different defect of the same function (the value-1 check). The transformer is
unchanged on JetBrains/lincheck `master`. Glide hits it in `CachedHashCodeArrayMap.hashCode` (`hashCode =
super.hashCode()`, `CachedHashCodeArrayMap.java:50-54`); `RequestOptions`, `RequestBuilder` and the transition options
also call `super.hashCode()`. Fix: leave `invokespecial` calls alone (or call the exact super method).

**G3 — genuine, new (minor).** `LincheckInstrumentation.ensureClassHierarchyIsTransformed` walks superclass, interfaces,
companion and `clazz.enclosingClass` (`jvm-agent/.../LincheckInstrumentation.kt:735`); `Class.getEnclosingClass` loads
the enclosing class. It runs for every object of the test instance's graph (`ensureObjectIsTransformed`, line 795,
called from `LTS.createInitialStateInstance`). `tests/ToolGapEnclosingClassTest.kt` holds one object of the nested
interface `Glide.RequestOptionsFactory`; `Glide` implements `android.content.ComponentCallbacks2` (`Glide.java:57`),
absent from the classpath. Plain run: `one() = 1`; `classic`: `NoClassDefFoundError: android/content/ComponentCallbacks2`
at `Class.getEnclosingClass` ← `LincheckInstrumentation.kt:735` ← `:730` ← `:795` ← `LTS.kt:272`
(`verify-logs/ToolGapEnclosingClassTest.classic.log`). The JVM itself never loads the enclosing class of a nested type.
Harmless on a complete classpath; on Android libraries tested with stubs it crashes the run. Not catalogued.

**G2 — L26**, as the agent presents it; not re-run. My `sc` numbers above (≈200 ms per execution, 540 events per graph)
are consistent with it.

## Runs (10 `hunt-*` calls, no jcstress)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` of the 4 new test files | compiled |
| 2 | `FindingEntryCacheClearTest classic` | FAIL, 7.5 s (F1) |
| 3 | `VerifyEntryCacheClearHangTest classic` | FAIL, 30.8 s: `get(3): <hung>` (F1) |
| 4 | `FindingEntryCacheGetRaceTest jmm` | FAIL, 25.4 s (F2) |
| 5 | `VerifyEntryCacheGetRaceTest reduced` | PASS, 38.9 s: SC exhausted 1,819, JMM `k2,null` (F2) |
| 6 | `VerifyEntryCacheGetRaceTest original` | TIMEOUT 240 s after classic PASS and SC 93 + 381 executions (F2) |
| 7 | `VerifyChromiumRerunTest classic` (the agent's F3 and F4 `classic()` in one JVM) | FAIL, 30 s: both reproduced |
| 8 | `ToolGapSuperHashCodeTest classic` | FAIL, 3 s: `StackOverflowError` (G1) |
| 9 | `ToolGapEnclosingClassTest classic` | FAIL, 2.2 s: `NoClassDefFoundError` (G3) |
| 10 | `ChromiumRequestSerializerGuardedTest classic` | FAIL, 70 s: scenario 1 passed, scenario 2 L1 never told (F3, F4) |

`hunt-herd` (free): the three agent files and three new ones (results above). Logs are in `out/verify-logs/`; the agent's
logs in `out/logs/` are untouched. Fetched upstream files (GET) are in `verify-downloads/` (ignored by git).
Corrected write-ups: `explanations/F1.md` (the "nobody can reach it" claim was wrong: a waiting `get` hangs; `DecodeJob`
sentence), `F2.md` (`sc`/`classic` evidence, herd variants, ART, the `EntryCache` contract line), `F3.md` (guarded test,
`master` options), `F4.md` (PR #5808); `stories/F1.json` outcome. All four stories pass `--check-story`.
