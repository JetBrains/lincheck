# Lead verification — netty/netty 4.2.21.Final (netty-common, netty-buffer)

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `MpscIntQueue.offer` reports full after a completed `poll` made room | Confirmed: BUG-JMM-SB, reproduced on x86 (jcstress log: 25,621,094 of 246,136,578 samples, 10.41%). The Javadoc says `offer` returns false "because the queue is full". Member of the queue family; counted as a contract violation like JCTools, whose algorithm it ports. | jcstress log; `MpscIntQueue.java` lines 144–172. |
| F2 `ConcurrentSkipListIntObjMultimap.containsKey`/`get` miss a key that is mapped during the whole call | Confirmed: BUG-SC. `doGet` steps over a deleted node without re-reading its predecessor, and the multimap inserts an equal key *in front of* the existing node. | Source lines 568–580 and 644–660; classic trace in the log. |
| F3 `refCnt()` of a released object reports 1 while a failing `retain()` is in flight | Accepted: BUG-SC, low severity (needs a `retain` of an already released object). | Agent's excerpt of `RefCnt.java`; not re-derived. |
| F4 two `release(n)` calls both fail from stale plain reads | Listed as JMM-SPEC-ONLY/by design rather than a bug: each thread releases references that the other thread is retaining concurrently, with no ordering between them, and the plain read in `release0` is a deliberate fast path. | Scenario read; not re-run. |
