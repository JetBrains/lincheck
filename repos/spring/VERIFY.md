# Lead verification — spring-projects/spring-framework, spring-core 7.0.10

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `SubscriberInputStream.read()` turns `onError` into a clean end of stream | Confirmed: BUG-JMM-WEAK for the `-1` outcome. `done` and `error` are plain fields written `error` first, `done` second, and read in the opposite order; JAM21 and the Arm model allow the reader to see `done` without `error`. The "exception without a cause" variant needs two reads of one plain field to disagree and is listed as JMM-SPEC-ONLY. | Source lines 87–89, 146–155, 207–218; herd files re-run (`SubscriberErrorLost`: Sometimes under JAM21 and AArch64). |
| F2 `read()` stays parked after `onComplete` | Reclassified: JMM-SPEC-ONLY. JAM21 allows it, the Arm model forbids it for HotSpot's instructions with and without LSE, x86 forbids it. | herd files re-run (JAM21 Sometimes; AArch64 Never twice; volatile-CAS variant Never). |
| F3 `close()` during a blocked single-byte `read()` never cancels the subscription | Confirmed: BUG-SC. The CLOSED branch of `read()` lacks the `cancel()` that the CLOSED branch of `read(byte[], int, int)` has. | Source lines 220–223, 271–275, 349–361; Javadoc sentence quoted by the agent. |
| F4 `ConcurrentLruCache` exceeds its capacity | Accepted as reported: BUG-SC, low severity (classic trace). | Not re-derived. |
| C1, C2 | Unverified candidates (never run). | — |
