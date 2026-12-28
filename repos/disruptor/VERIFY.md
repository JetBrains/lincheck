# Lead verification — LMAX-Exchange/disruptor 4.0.0

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `addGatingSequences` on a live ring: the joining thread CASes the gating array and then reads the cursor with `Sequence.get()`, which since 4.0.0 is a plain read followed by an acquire fence | Confirmed: BUG-JMM-WEAK. Dekker protocol with one side unfenced. Impossible on x86 (`lock cmpxchg`); the Arm model allows it with an LL/SC CAS and forbids it with `CASAL`. | `Sequence.java` lines 85–118, `SequenceGroups.java` lines 40–56, `SingleProducerSequencer.java` lines 96–119; herd files re-run (results as reported). |
| F2 `SingleProducerSequencer.hasAvailableCapacity(int)` refreshes `cachedValue` without the StoreLoad fence | Confirmed: BUG-JMM-SB, reproduced on x86 (jcstress log: 3,511,514 of 116,870,215 samples). Known upstream: open PR #525 of 2026-11-13 (checked through the GitHub API). | Source lines 91–118; jcstress log. |
| F3 `tryPublishEvent` reports no capacity while the consumer finds nothing | Confirmed real (jcstress 1.43%), by design: `Sequence.set` is documented as an ordered write, nothing promises a linearizable queue. Goes into the queue family table. | jcstress log; Javadoc of `Sequence.set`. |
