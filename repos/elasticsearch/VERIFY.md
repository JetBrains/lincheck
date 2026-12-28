# Lead verification — elastic/elasticsearch 9.5.6

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs and the sources.
No relaxed-memory candidate came out of this repository.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `Cache` links an entry into the LRU list after it has been invalidated | Confirmed: BUG-SC. `computeIfAbsent` makes the new entry visible (`future.complete(entry)`, line 500) before `promote` links it into the LRU list (line 501). An `invalidate` in that window removes the mapping (lines 283–292), but `delete` → `unlink` acts only on entries in state `EXISTING` (lines 885–890, 906–909), so it neither unlinks nor notifies; `promote` then takes `case NEW -> linkAtHead(entry)` (lines 853–858). The cache ends with an entry that `get` does not find, `count()` counts, and no removal notification for the invalidation. | `Cache.java` lines 282–292, 494–503, 852–860, 884–892, 904–914; log statuses (`FindingCacheGhostEntryTest`: all three FAIL). The `put` variants ran under the classic checker only (records crash `sc`/`jmm`). |
| T1 any field access on a Java record instance crashes `sc` and `jmm` | Accepted; the same gap was reported for pulsar and neo4j. | Log status of `LiveVersionMapProtocolTest.sc` (CRASH). |
| `LiveVersionMapProtocolTest` classic failure | The agent's own diagnosis: WRONG-TEST (result encoding), fixed in the source but not re-run. Not counted in either direction. | — |
