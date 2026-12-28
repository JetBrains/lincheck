# Lead verification — questdb/questdb (sequence classes of 9.3.5, identical in 10.2.0)

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs, the sources and the litmus files.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `MPSequence.next()` reports "full" and `MCSequence.next()` reports "empty" for a queue that is neither | Agreed: by design. `Sequence.next()` documents "-1 if full / empty", not "only if", and the callers retry. Listed in the queue family table without a hardware measurement. | `SeqFullEmptySb` re-run (JAM21: Sometimes); log statuses (`sc` PASS, `jmm` FAIL; the single-producer control passes). |
| F2 A subscriber of `MCSequence` takes "available" from the plain field `cache` and reads a slot the publisher has not made visible to it | Listed as BUG-JMM-WEAK with a marked caveat: **the two models disagree.** `next()` is `cached = cache` (plain), `current = value` (volatile), CAS of `value`; the caller then reads the slot (lines 69–87). Nothing in the JLS orders the plain read of `cache` before the later plain reads of the slot. The Arm model allows the slot to be read before `cache` when the CAS is an `LDAXR`/`STLXR` pair and forbids it with `CASAL`; JAM21 forbids it, because it treats the successful CAS between the two plain reads as ordering them (with a separate volatile read and write instead of the CAS it answers Sometimes). Impossible on x86. Upstream discussed this reordering in #1881 and closed it for lack of a reproduction (per the agent; not re-read by the lead). | `MCSequence.java` lines 66–88; herd files re-run: `McCacheRelay2` Never (JAM21), `McCacheRelay2-llsc` Sometimes, `McCacheRelay2-casal` Never, `McCacheRelay2VolReadVolWrite` Sometimes, `McCacheRelay2AcquireTwin` Never; log statuses (`sc` PASS, `jmm` FAIL). |

Lead run (2026-11-18): `SeqMcCacheRelayTest` `classic` PASS.
