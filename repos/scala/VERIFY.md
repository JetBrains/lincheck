# Lead verification — scala/scala, scala-library 2.13.18

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass) and the log statuses.
No finding came out of this repository.

| Agent result | Lead verdict | What was re-checked |
|---|---|---|
| `TrieMap`: 5 custom and 4 random scenarios pass under `jmm` | No finding; not known whether the scenarios were exhausted. | Log status. |
| `LazyList`: passes under `classic`; `sc` and `jmm` stop with internal errors of the checker | No verdict under the relaxed model. | Log statuses. |
| C1 `Enumeration.values`: two first callers can each build a `ValueSet`, and a reader could see one before its non-final field | Not counted and not confirmed: the checker passes (the agent attributes that to a gap: field stores before the super-constructor call are not recorded), and on HotSpot the barrier at the end of a constructor that writes a final field masks it. Listed under unverified candidates. | — |
| Tool gaps G1–G5 | Accepted as reported; G1 is new and added to the Lincheck notes. | — |
