# Verification — apache/pekko (org.apache.pekko:pekko-actor_2.13:2.0.0, JDK 17)

The testing agent tested 2.0.0, the newest release, instead of 1.7.1.
1.7.1 has the `sun.misc.Unsafe` code that the first run tested in Akka 2.8.8.
It also has the same `pollNode` (`out/upstream/AbstractBoundedNodeQueue.v1.7.1.java:176-180`)
and the same `with MultipleConsumerSemantics` (`out/verify-upstream/Mailbox.v1.7.1.scala:421-425`),
so F1 is present in 1.7.1 too (from reading; not run).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 (BUG-SC) `BoundedNodeMessageQueue` loses and duplicates messages with two consumers | **REAL-BUG** (BUG-SC, critical) | Source lines of `pollNode`/`poll`; `classic` re-run (FAIL, same trace); contract: marker Scaladoc, routing guide, the configurator's check, and the contrary Scaladoc; a real `ActorSystem` with a `BalancingPool` on `NonBlockingBoundedMailbox` (accepted, messages lost and duplicated); plain threads on the bare queue (lost and duplicated); Akka #17425, PRs #17267, #18449, #19876; Pekko issue search, `main`, newest release |

## F1. `BoundedNodeMessageQueue` is marked `MultipleConsumerSemantics`, so Pekko accepts it for a `BalancingPool`, where concurrent dequeues lose and duplicate messages

### Source (re-derived from `sources/`)

`BoundedNodeMessageQueue.dequeue` is `poll()` (`Mailbox.scala:450`).
`poll` returns `n.value` of the node `pollNode` returns (`AbstractBoundedNodeQueue.java:168-171`).
`pollNode` (`AbstractBoundedNodeQueue.java:177-190`):
`getDeq()` (179, `getVolatile`), `deq.next()` (180, `getAcquire`), `casDeq(deq, next)` (182, `compareAndSet`),
then `deq.value = next.value` (183, plain), `deq.setNext(null)` (184, `setRelease`), `next.value = null` (185, plain),
`return deq` (186).
After the CAS at 182, `next` is already the dummy node from which the next `pollNode` starts.
A second consumer can CAS past it and write its own message into it (183) before the first consumer copies from it,
or the first consumer can clear it (185) after the second one has written into it.
Only the CAS is safe for concurrent consumers; the copy at 183-185 is not.
The comment at line 187 ("else we retry (concurrent consumers)") is the only sign that the code expects them.

The re-run `classic` trace (`out/verify-logs/FindingBoundedMessageQueueMultiConsumerTest.classic.log`) matches
these lines exactly (Node#1 = dummy D, Node#2 = A with message 2, Node#3 = B with message 3):
T1 `getDeq` → D (179), `next()` → A (180), `casDeq(D, A)` true (182), switch;
T2 `getDeq` → A, `next()` → B, `casDeq(A, B)` true, reads B.value = message 3 and writes it into A (183),
overwriting message 2, `A.setNext(null)` (184), `B.value = null` (185), `poll` reads A.value → 3 (170);
T1 reads A.value → message 3 and writes it into D (183), `D.setNext(null)`, `A.value = null`,
`poll` reads D.value → 3. The final `dequeue` finds `deq` = B with no `next` and `enq` = B: `null` (188).
Result `dequeue(): 3 ‖ dequeue(): 3`, then `null`; message 2 is lost and 3 delivered twice.
The agent's `sc`/`jmm` logs show the other outcome (`2 ‖ null`, then `null`: message 3 lost); both follow from the same
window. No checker artefact of addendum §B1/§B3: it is a plain interleaving, every object is created in the scenario,
and real threads reproduce it (below).

### Contract

For the outcome to be a bug, two threads must be allowed to dequeue at once. The sources say both things:

- **For:** `Mailbox.scala:529-533`: "This is a marker trait for message queues which support multiple consumers,
  as is required by the BalancingDispatcher." `BoundedNodeMessageQueue` mixes it in (`Mailbox.scala:435-439`).
  The routing guide (`docs/src/main/paradox/routing.md:415-417`, tag v2.0.0, `out/upstream/routing.v2.0.0.md`)
  says what the marker promises: "Bear in mind that `BalancingDispatcher` requires a message queue that must be
  thread-safe for multiple concurrent consumers. So it is mandatory for the message queue backing a custom mailbox
  for this kind of dispatcher to implement org.apache.pekko.dispatch.MultipleConsumerSemantics."
- **Against:** `Mailbox.scala:431-432` (Scaladoc of `BoundedNodeMessageQueue`): "Lock-free bounded non-blocking
  multiple-producer single-consumer queue." `Mailbox.scala:707-710` (`NonBlockingBoundedMailbox`): "a
  high-performance, multiple-producer single-consumer, bounded MailboxType … It can't have multiple consumers, which
  rules out using it with BalancingPool (BalancingDispatcher) for instance." `AbstractBoundedNodeQueue.java:20`:
  "Lock-free bounded non-blocking multiple-producer single-consumer queue". `typed/mailboxes.md:92` (v2.0.0):
  "Backed by a very efficient Multiple-Producer Single-Consumer queue". Pekko's own test suite runs this mailbox only
  in `SingleConsumerOnlyMailboxSpec` with `maxConsumers = 1`
  (`actor-tests/.../MailboxConfigSpec.scala`, v2.0.0, `out/verify-upstream/MailboxConfigSpec.v2.0.0.scala`).

Does Pekko accept the configuration? Yes. `BalancingPool.newRoutee` (`routing/Balancing.scala:117-145`) always
registers a `BalancingDispatcherConfigurator` built from the user's `pool-dispatcher` section (129-140).
The configurator (`Dispatchers.scala:330-356`) sets `mailbox-requirement` to `MultipleConsumerSemantics` (313-318),
and for a `mailbox` (342-347) or `mailbox-type` (348-353) it only checks
`requirement.isAssignableFrom(mailboxes.getProducedMessageQueueType(mt))`.
`NonBlockingBoundedMailbox` is `ProducesMessageQueue[BoundedNodeMessageQueue]` (`Mailbox.scala:714-716`),
which carries the marker, so the check passes.
`BalancingDispatcher` then creates one queue (`BalancingDispatcher.scala:73`) and gives it to every routee's
`SharingMailbox` (92-93); the mailboxes of different routees run on different pool threads at the same time.
The documented form of the setting is `pool-dispatcher { mailbox = myapp.myprioritymailbox }`
(`RouterDocSpec.scala` `#config-balancing-pool4`, v2.0.0, `out/verify-upstream/RouterDocSpec.v2.0.0.scala:118-128`).
A `null` from `dequeue` ends the routee's turn (`Mailbox.scala:284-285`).

Shown with a real actor system (`tests/VerifyBalancingNonBlockingBoundedTest.kt`, method `actorSystem`, no Lincheck):
a `BalancingPool` of 4 routees from config with `pool-dispatcher { mailbox = nbb-mailbox }` and
`nbb-mailbox { mailbox-type = "org.apache.pekko.dispatch.NonBlockingBoundedMailbox", mailbox-capacity = 4000000 }`
starts without an error; all routees report the same `BoundedNodeMessageQueue@1be6f97f`; 8 pool threads consume.
Of 2,000,000 messages, 1,518 were never processed and 1,192 were processed twice (1,193 extra deliveries).
The capacity is twice the number of messages and no dead letter was logged, so nothing was dropped by design.
The deprecated route (`type = "org.apache.pekko.dispatch.BalancingDispatcherConfigurator"`,
`mailbox-type = NonBlockingBoundedMailbox`, used the same way in Pekko's `ActorMailboxSpec`) is accepted too:
2,369 lost and 2,225 duplicated of 2,000,000.

Judgement: Pekko accepts the configuration, builds the shared queue, and the type-level marker on which its own
safety check relies is the promise the routing guide states. The Scaladoc warns against it,
so the class contradicts itself. The upstream maintainers named the marker as the defect (below).
Per the lead's rule for this point (accepted configuration → real bug of the configuration Pekko allows): **REAL-BUG**.
The MPSC algorithm itself is correct for its single-consumer use. The defect is the `MultipleConsumerSemantics` mix-in
(or, equivalently, a queue that does not live up to it). Removing it makes the configurator reject the setting.

### Evidence independent of Lincheck's memory model

- `classic` re-run: FAIL (`dequeue(): 3 ‖ dequeue(): 3`, then `null`), trace as above.
- Real threads, actor system: see above (`out/verify-logs/VerifyBalancingNonBlockingBoundedTest.actorSystem.log`).
- Real threads, bare queue (`threads`): 4 threads drain a pre-filled `BoundedNodeMessageQueue(20000)` 200 times:
  11,441 messages lost, 9,580 extra deliveries, 126 of 200 rounds wrong
  (`out/verify-logs/VerifyBalancingNonBlockingBoundedTest.threads.log`).

### Upstream

- akka/akka-core#17425 "Possible bug in AbstractBoundedNodeQueue" (opened 2015-05-08 by drewhk, closed 2015-09-11),
  for user PR #17267 ("The pollNode() function has issues that leads to missing and duplicate values").
  drewhk on #17425: "Probably no issue apart from ensuring that the corresponding mailbox is marked as
  SingleConsumerSemantics."
  On #17267, rkuhn: "while this is not a suitable MPMC queue, it is a perfectly fine MPSC queue (apart from the
  spinlock), so it does work for Actors unless used with a BalancingDispatcher"; viktorklang: "I think it was
  originally documented to be an MPSC queue, I think the appropriate fix is to reinstate that documentation-wise."
  #17267 was closed unmerged.
- PR #18449 "Document NonBlockingBoundedMailbox to be single-consumer" (merged 2015-09-11) changed only the docs
  (Scaladoc and mailboxes.rst) and kept `with MultipleConsumerSemantics` (`out/verify-upstream/akka-pr-18449.diff`).
- PR #19876 (2016, nepotism fix): its first version proposed removing the marker and throwing for use with a balancing
  pool; patriknw asked "so MultipleConsumerSemantics was completely wrong?"; the PR was cut down to the nepotism fix and
  the marker stayed.
- apache/pekko: no issue or PR mentions `NonBlockingBoundedMailbox`, `BoundedNodeMessageQueue` or
  `MultipleConsumerSemantics` (GitHub search, 2026-12-08). #3384 / #2172 are about removing the deprecated
  `BalancingDispatcherConfigurator` route, not about this queue; `BalancingPool` keeps using the configurator internally.
- Not fixed: 2.0.0 is the newest release (Maven Central metadata); `main` (HEAD 99cd73c, 2026-12-08) has the same
  `pollNode` and the marker (`out/verify-upstream/Mailbox.main.scala:435-439`,
  `out/verify-upstream/AbstractBoundedNodeQueue.main.java:177-190`).

### Explanation and story

`explanations/F1.md`: line numbers re-checked; brief now says Pekko accepts the queue for a balancing pool and gives
the real-run numbers; the configurator reference corrected from lines 348-353 to 337-353 (the documented `mailbox`
setting goes through 342-347), `Mailbox.scala:714-723` and `BalancingDispatcher.scala:92-93` added, and a paragraph on
the actor-system run added.
`stories/F1.json`: the links after T1's step corrected from `D;  B` to `D;  A;  B`;
`--check-story`: 9 steps, 0 problems.

## Runs made by the verifier (4 `hunt-*` calls)

| Call | Result |
|---|---|
| `bin/hunt-compile repos/pekko` (the finding test had changed after the agent's last compile; new verifier test) | compiled 5 files |
| `HUNT_LOG_DIR=repos/pekko/out/verify-logs bin/hunt-run repos/pekko FindingBoundedMessageQueueMultiConsumerTest classic 120` | FAIL, 3.3 s |
| `HUNT_LOG_DIR=… bin/hunt-run repos/pekko VerifyBalancingNonBlockingBoundedTest actorSystem 300` | FAIL (lost/duplicated), 11.7 s |
| `HUNT_LOG_DIR=… bin/hunt-run repos/pekko VerifyBalancingNonBlockingBoundedTest threads 300` | FAIL (lost/duplicated), 3.1 s |

The agent's other structures (`AbstractNodeQueue`, `AbstractBoundedNodeQueue` single-consumer,
`SerializedSuspendableExecutionContext`: all NO-FINDING under `jmm`) were not re-run.
Upstream pages fetched by the verifier are in `out/verify-upstream/`.
