# Verification — undertow-io/undertow (io.undertow:undertow-core:2.4.4.Final, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `FastConcurrentDirectDeque.pollFirst()` returns an element that is not the first (JDK-8188900 in the copy; BUG-SC) | REAL-BUG (BUG-SC, high) | Source (`pollFirst`/`first()`/`succ`/`pollLast`, 882–936, 704–721, 681–686, linking CASes 325–326, 357–358) against the JDK diff `10dded5f` (both sides) and jdk17u; classic re-run FAIL; contract quotes (class Javadoc, design note, `Deque`); Undertow's own users; `main` byte-identical (GET); JBS status (GET) |
| first run's F65 / JDK-8256833 in the copy (`FindingDirectDequeRemovesSecondTest`, no key of its own) | REAL-BUG as **F4** (BUG-SC, high) | Source (914–924, 316–326, 732–741, 894); classic re-run FAIL; sequential orders enumerated; JDK 17's recheck compared; explanation and story written |
| F2 `LRUCache.add()` throws `NullPointerException` when concurrent removes empty the access queue (BUG-SC) | REAL-BUG (BUG-SC, high) | Source (`add` 83–109, `remove` 157–168, `removeToken` 858–866); classic re-run FAIL; which operations can empty the queue; Undertow callers; JIRA/GitHub (GET) |
| F3 two concurrent `LRUCache.add()`s each poll their own entry; capacity-1 cache never evicts again (BUG-SC) | REAL-BUG (BUG-SC, high), title corrected | Source (`add`, `get` 111–131, `bumpAccess` 137–155, token CASes 226–246); classic re-run FAIL; three verifier follow-up runs (LRU mode with re-queueing `get`s, FIFO mode, full cache) all FAIL with a permanently exceeded bound; contract read for an "approximate" escape |

## F1. `FastConcurrentDirectDeque.pollFirst()` returns an element that is not the first one

**Source.** The class header says "Based on revision 1.88 of ConcurrentLinkedDeque. This is the version used in JDK 9
b156." (`FastConcurrentDirectDeque.java:85-86`); PR #486 ("UNDERTOW-987 Providing Java 9 variant of
FastConcurrentDirectDeque which doesn't use Unsafe", merged 2017-02-13) brought it in, eight months before the JDK fix.
`peekFirst`, `peekLast`, `pollFirst` and `pollLast` (lines 882–936) are, token for token, the `-` side of
openjdk/jdk@10dded5f ("8188900: ConcurrentLinkedDeque linearizability", Doug Lea, 2017-10-14; the diff is in
`upstream/jdk-commit-10dded5f-8188900.json`). `first()` (704–721) is unchanged by that commit.
`pollFirst` calls `first()` once and then only follows `next` (`succ`, 681–686: `p.next`, or `first()` again only
for a self-linked node). The fixed JDK code keeps the start node as `first`, and after reading an item checks
`if (first.prev != null) continue restart;` before the CAS (jdk17u `ConcurrentLinkedDeque.java:913-925`); jdk17u
also rechecks before `return null` (`pollLast`, lines 946–950), which the 2017 commit did not yet have.
`linkFirst` makes a node first with `PREV.compareAndSet(p, null, newNode)` (326) and `linkLast` makes one last with
`NEXT.compareAndSet(p, null, newNode)` (358); both CASes can hit the start node S while `pollFirst` stands on it.
All fields are `volatile` (`Node`, 291–295); the plain `set`s before the publishing CAS (303, 325, 357) play no role.

**Evidence.** `classic` re-run FAIL (`out/verify-logs/FindingDirectDequePollFirstTest.classic.log`), identical to the
agent's: empty deque; `pollFirst(): 42` ‖ `addFirst(0)`, `addLast(42)`; then `pollFirst(): 0`. Trace: `first()`
returns Node#1 (S), one switch, thread 2 runs `p.prev.compareAndSet(null, Node#2)` and `p.next.compareAndSet(null,
Node#3)`, thread 1 reads `p.item ➜ null`, `succ(Node#1): Node#3`, `p.item ➜ 42`, CAS true. 42 can never be first:
when it is added, 0 is already in front. This is the JDK's own `testBug8188900`. The agent's random `DirectDequeTest`
(classic FAIL, agent's log) also shows the `pollLast` mirror: `addLast(0)`; `addLast(0)`, `pollFirst(): 0` ‖
`pollLast(): null` — `pollLast` starts at the old last node, loses its CAS to `pollFirst`, walks back to S and returns
`null`, never seeing the new last node, although the deque is never empty. No B1/B3 shape: plain interleaving of
volatile reads and CASes in Undertow's own class (not a `java.util.concurrent` class); no static state.

**Contract.** The class keeps the JDK's promises word for word. Class Javadoc, lines 48–50: "an unbounded concurrent
{@linkplain Deque deque} based on linked nodes. Concurrent insertion, removal, and access operations execute safely
across multiple threads."; lines 71–72: "This class and its iterator implement all of the optional methods of the
Deque and Iterator interfaces." The only documented weakenings are weakly consistent iterators (56–57), an inaccurate
`size` (59–63) and non-atomic bulk operations (65–69). Design note, lines 233–235: "We believe (without full proof)
that all single-element deque operations (e.g., addFirst, peekLast, pollLast) are linearizable"; the admitted anomaly
(236–241) is about an observer iterating. `pollFirst` has no Javadoc of its own and implements `Deque.pollFirst`:
"Retrieves and removes the first element of this deque, or returns null if this deque is empty." (JDK 17
`Deque.java:302-303`, fetched from openjdk/jdk17u).

**Reach.** In undertow-core 2.4.4 every user takes the deque as a FIFO queue: `InMemorySessionManager` (154, 188,
477–478, 605: `poll`, `offerLastAndReturnToken`, `removeToken`), `LRUCache` (103, 141–152, 162, 172: `poll`,
`offerLastAndReturnToken`, `removeToken`, `clear`), `DirectBufferCache` (121, 159–181: iteration,
`offerLastAndReturnToken`, `removeToken`), `ActiveRequestTrackerHandler` (65–67: `add`, `remove(Object)`).
No call of `addFirst`/`offerFirst`/`push`/`offerFirstAndReturnToken`/`pollLast`/`peekLast` on these deques. In that mode the agent's `DirectDequeTokenTest` passes `jmm`. The class is public API of `undertow-core`, so
the verdict is about the class; the reach goes into the notes.

**Upstream.** JDK-8188900: Resolved/Fixed in JDK 10 (JBS REST, GET). Undertow: not found (JIRA text search
`FastConcurrentDirectDeque`, `ConcurrentDirectDeque`, `8188900`, `pollFirst`, `linearizable` → UNDERTOW-902, -1331,
-1550, -1933, none about ordering; GitHub issue/PR search → only #486, the import itself, and the experimental change, a missing `return`
in `getUnsafe`). `FastConcurrentDirectDeque.java`
and `PortableConcurrentDirectDeque.java` on `main` are byte-identical to 2.4.4 (fetched and diffed).
`PortableConcurrentDirectDeque` has the same pre-fix loops (905–957); not run (unreachable on Java 17 via
`ConcurrentDirectDeque.newInstance()`, 33–47).

**Severity.** high: `pollFirst()`, a core operation, removes and returns the last element while the first is present
(same rating as ignite F2, the same bug in Ignite's copy).

## F4. `FastConcurrentDirectDeque.pollFirst()` removes an element that is no longer the first (JDK-8256833)

The agent ran the first run's F65 scenario as `FindingDirectDequeRemovesSecondTest` and found it present, but filed it
under F1. It gets its own key, as in ignite (F1 = JDK-8256833, F2 = JDK-8188900): the JDK's fix for F1 does not remove
it, and the JDK still has it.

**Source.** `pollFirst` (914–924) reads `p.item` (917) and CASes it (918) with nothing in between or before that
checks the start node is still first. `addFirst` → `linkFirst` reads `S.prev ➜ null` (316), sets `N2.next = S` (325) and
CASes `S.prev` from `null` to N2 (326, "Successful CAS is the linearization point"). Between `first()` and the item CAS,
`pollFirst` therefore can take the element that is now second.

**Evidence.** `classic` re-run FAIL (`out/verify-logs/FindingDirectDequeRemovesSecondTest.classic.log`), identical to the
agent's: `addLast(1)`; `pollFirst(): 1` ‖ `addFirst(2)`, `peekLast(): 1`. Trace: `first(): Node#2` (S), `p.item ➜ null`,
`succ(Node#2): Node#1`, switch before N1's item is read; thread 2: `p.prev.compareAndSet(null, Node#3): true`, then
`last(): Node#1`, `p.item ➜ 1`; thread 1: `p.item ➜ 1`, `compareAndSet(1, null): true`. Sequential orders of the
parallel part: before `addFirst(2)` → `peekLast` sees `[2]` → 2; between → `pollFirst` = 2; after `peekLast` →
`pollFirst` = 2. None gives `pollFirst = 1` with `peekLast = 1`. One switch, volatile/CAS accesses only.
In this run the JDK's recheck (jdk17u lines 917–920) would have restarted, because N2 was linked before the item read;
the JDK fails only when the `addFirst` falls between the recheck and the CAS (first run F65). Undertow's copy has
both windows, from `first()` to the CAS.

**Contract.** As F1 (lines 48–50, 71–72, 233–235; `Deque.pollFirst`, JDK 17 `Deque.java:302-303`).

**Upstream.** JDK-8256833 "[concurrency-interest] ConcurrentLinkedDeque is non-linearizable": Open, fix version tbd
(JBS REST, GET); first run F65. Not reported to Undertow (searches as F1); `main` byte-identical.

**Severity.** high: same effect as F65 (high) and ignite F1. Reach as F1: Undertow itself never inserts at the front.

## F2. `LRUCache.add()` throws `NullPointerException` when concurrent removals empty the access queue

**Source.** `add` (`LRUCache.java:83-109`): `cache.get` (84), `new CacheEntry` (94), `putIfAbsent` (95), `bumpAccess`
(100; `claimToken` 138, `offerLastAndReturnToken` 146, `setToken` 151), then `if (cache.size() > maxEntries)` (101),
`oldest = accessQueue.poll()` (103), `if (oldest != value) this.remove(oldest.key())` (104–105). No null check:
`null != value` is true and `oldest.key()` throws. `remove(key)` (157–168): `cache.remove`, `clearToken` (`getAndSet`
null, 243–246), `removeToken` (`FastConcurrentDirectDeque.java:858-866`: CAS loop on `item` to null, then `unlink`).
`pollFirst` skips nodes whose item is null and returns `null` at the end (923).

**Evidence.** `classic` re-run FAIL (`out/verify-logs/FindingLruCacheNpeTest.classic.log`), identical to the agent's:
capacity 1, `add(5)`; `add(2): NullPointerException` ‖ `remove(5): 50`, `remove(2): 20`; stack trace
`LRUCache.add(LRUCache.java:105)`. Trace: `cache.size(): 2`, `poll` reads `p.item ➜ CacheEntry#1` (e5), switch, both
removes, `compareAndSet(CacheEntry#1, null): false`, `succ` → e2's node (empty), `poll(): null`, `key()` throws.
The poll itself is linearizable here (it returns `null` after both removes emptied the queue), so F2 does not depend
on F1/F4. In every sequential order `add` returns normally.

**What can empty the queue.** Each `add` appends one node before it polls, and `bumpAccess` from `get` removes one
node only to append another. Counting nodes, a poll can find the queue empty only if a caller's `remove` (157–168), `clear`
(170–173) or `get` dropping an expired entry (117–121) took nodes out during the window. So F2 needs one of those
next to an evicting `add`: in Undertow, `ModClusterContainer.failoverDomains` (`new LRUCache<>(100, 5 * 60 * 1000)`,
line 65; `remove` 204, `add` 295, `get` 459). `CachingResourceManager` makes its `add`s (166, 188) and removals
(135, 155, 215) under the write lock of its `ReentrantReadWriteLock`, so it is not affected. `PathHandler` never
removes.

**Contract.** `LRUCache.java:31` "A non-blocking cache where entries are indexed by a key." — a cache shared between
threads (CHM map, CAS-managed tokens); nothing documents an exception from `add`. Undertow's own
`InMemorySessionManager` guards the same poll: `if(key == null) { break; }` (154–157).

**Upstream.** Not found: Undertow JIRA (redhat.atlassian.net REST, GET) text searches `LRUCache`, `accessQueue`,
`cache NullPointerException`, `LRU cache`, `cache eviction` (no related issue); GitHub search `LRUCache` → #1639
(UNDERTOW-2382, the switch of `LearningPushHandler` to `LRUCache`), #1113, #737, unrelated. `LRUCache.java` on `main`
byte-identical to 2.4.4.

**Severity.** high: a core operation (`add`) throws an unchecked exception to the caller.

## F3. Concurrent `LRUCache.add()`s can poll their own new entry instead of the oldest; such entries are never evicted, and the cache stays over capacity for good

**Source.** `add` puts the entry into the map (95) before `bumpAccess` appends it to the queue (100, 146). When it then
sees `cache.size() > maxEntries` (101) it polls (103) and skips the eviction if the polled entry is its own (104). The
poll has already taken the entry out of the queue, and nothing puts it back: the entry keeps a token for an emptied
node (`setToken`, 151; `claimToken`/`clearToken`, 226–246). Re-queueing happens only in `get`, when `hit()` returns a
multiple of `SAMPLE_INTERVAL` = 5 (44, 124–127; `hits` starts at 1, so the 4th `get` and then every 5th), and never
in FIFO mode (`if(!fifo)`, 124). An entry outside the queue (an "orphan") leaves the map only through `remove`
(157–168), `clear` (170–173) or a `get` after its expiry (116–121, lazily, only for the key read).
So for capacity 1: once orphans exist and the queue is empty, every new key also becomes an orphan (its own `add`
polls it back); once the queue holds an entry again (LRU re-queue), each `add` of a new key evicts exactly one queued
entry and inserts one, so the size never goes back down.

**Evidence.** All `classic`, all FAIL, all one thread switch:
- agent's test re-run (`out/verify-logs/FindingLruCacheNoEvictionTest.classic.log`): empty, capacity 1;
  `add(2)` ‖ `add(3)`; then `add(4)`, `add(5)`, `size(): 4`. Trace: thread 2 inside `linkLast` (347–348) with e3 in the
  map, thread 1's whole `add(2)` (`poll` → its own e2), thread 2 links e3, `cache.size(): 2`, `poll(): CacheEntry#1`
  (its own e3).
- verifier, `tests/VerifyLruCacheOrphansLruTest.kt` (`out/verify-logs/VerifyLruCacheOrphansLruTest.classic.log`):
  the same race, then `add(4)`, `add(5)`, `get(2)` ×4 (= 20 each; the 4th re-queues e2), `add(6)`, `add(7)`,
  `get(2): null`, `get(3): 30`, `size(): 4`. Eviction resumes after the re-queue, but it evicts the often-read entry 2
  and then 6, keeps the orphans 3, 4, 5, and the size stays 4 (sequentially: `get` = null, size 1).
- verifier, `tests/VerifyLruCacheOrphansFifoTest.kt` (FIFO, as `PathHandler`): the same race, `add(4)`, `add(5)`,
  `get(2)` ×5 (= 20), `add(6)`, `add(7)`, `size(): 6` — no `get` re-queues, every new key stays.
- verifier, `tests/VerifyLruCacheFullOrphanTest.kt`: capacity 1 already holding 5; `add(2)` ‖ `add(3)`; `add(4)`,
  `add(6)`, `size(): 2`. Trace: thread 2's `add(3)` sees size 2 and starts its poll at the start node; thread 1's whole
  `add(2)` runs and evicts 5; thread 2's poll then returns its own e3 (linearizable: e5 is gone). e3 stays forever.
  So a full cache is hit too, not only an empty one.
None of these depends on the deque bugs: every poll in the traces returns the head of the queue at its linearization
point. Volatile/CAS accesses only, objects created per invocation, keys ≥ 2.

**Contract.** Class Javadoc, `LRUCache.java:33-35`: "To reduce contention, entry allocation and eviction execute in a
sampling fashion (entry hits modulo N). Eviction follows an LRU approach (oldest sampled entries are removed first) when
the cache is out of capacity."; `maxEntries`, 54–57: "Max active entries that are present in the cache." The sampling
sentence is about when hits re-queue entries (124–127); every `add` of a new key into a full cache evicts (101–106).
Nothing calls the bound approximate. A short overshoot while two adds race would be acceptable for a non-blocking cache;
what the runs show is not short: the orphans are never evicted, the size never returns to `maxEntries`, and in FIFO mode
(and LRU mode until a re-queue) the cache grows by one entry per new key. The bound matters to Undertow: PR #1639 fixed
CVE-2024-3653 (UNDERTOW-2382, "LearningPushHandler can lead to remote memory DoS attacks") by storing the push entries in
`LRUCache`s, which `LearningPushHandler` fills without a lock (`pushes.add`, line 192); `PathHandler(cacheSize)` uses a
FIFO `LRUCache` (62) keyed by the request path and fills it from request threads (83–94).

**Larger capacities.** Not run. An `add` polls its own entry only when every older queued entry has already been polled
by other adds, so with a full cache of capacity N it needs N other evicting adds in flight; it is easiest while the cache
fills or for small capacities. Each occurrence leaves one more entry that no eviction reaches.

**Upstream.** Not found (searches as F2, plus `LearningPushHandler`, `PathHandler cache`); `main` unchanged.

**Severity.** high: a resource leak — the cache's bound is lost permanently, and in FIFO mode the cache keeps every new
key (e.g. `PathHandler` with a cache: one entry per distinct request path).

**Title corrected.** The agent's "afterwards a capacity-1 cache never evicts again" is true in FIFO mode and in LRU mode
until a `get` re-queues an entry; after that, eviction resumes but the size does not come down. The permanent part is
the exceeded bound, which the new title states.

## Not findings

- The over-eviction interleaving of the same race (both adds evict, the cache ends empty or with fewer entries than
  `maxEntries`) is allowed for a cache and passes the agent's tests; not a candidate.

## Runs made (8 `hunt-*` calls)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/undertow` (the three `Verify*` files only) | compiled 3 files |
| 2 | `hunt-run … FindingDirectDequePollFirstTest classic 120` | FAIL (9.9 s) |
| 3 | `hunt-run … FindingDirectDequeRemovesSecondTest classic 120` | FAIL (10.2 s) |
| 4 | `hunt-run … FindingLruCacheNpeTest classic 120` | FAIL (13.0 s) |
| 5 | `hunt-run … FindingLruCacheNoEvictionTest classic 120` | FAIL (14.5 s) |
| 6 | `hunt-run … VerifyLruCacheOrphansLruTest classic 120` | FAIL (13.3 s), `size(): 4` |
| 7 | `hunt-run … VerifyLruCacheOrphansFifoTest classic 120` | FAIL (11.9 s), `size(): 6` |
| 8 | `hunt-run … VerifyLruCacheFullOrphanTest classic 120` | FAIL (13.0 s), `size(): 2` |

All with `HUNT_LOG_DIR=repos/undertow/out/verify-logs`, JDK 17. No herd or jcstress: every candidate is a plain
interleaving (`classic` FAIL). GET requests: raw.githubusercontent.com (Undertow `main` sources, jdk17u `Deque.java` and
`ConcurrentLinkedDeque.java`, openjdk/jdk master `ConcurrentLinkedDeque.java`), api.github.com search, Undertow JIRA REST
search, JBS REST for JDK-8188900 and JDK-8256833.

## Changes to the agent's files

- `explanations/F1.md`: one thread switch (not two), `succ` described exactly, Javadoc lines 49–50, `pollLast` mirror
  mentioned, F65 reference replaced by F4. `stories/F1.json` unchanged (checked).
- `explanations/F2.md`: added which operations can empty the queue. `stories/F2.json` unchanged (checked).
- `explanations/F3.md`: the "never evicts again" claim narrowed to FIFO mode / an empty queue, the LRU re-queue case,
  the full-cache case and the verifier's runs added; larger capacities stated as reasoned. `stories/F3.json` unchanged
  (checked; it shows the agent's run, whose values it matches).
- New: `explanations/F4.md`, `stories/F4.json`; `tests/Verify*.kt`.
