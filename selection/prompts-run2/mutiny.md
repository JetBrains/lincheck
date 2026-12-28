# Brief: smallrye/smallrye-mutiny (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/mutiny/`. Work only inside that directory.

## Your repository
- GitHub: smallrye/smallrye-mutiny (937 stars on 2026-12-08)
- Directory: `./repos/mutiny/`
- Artifacts: io.smallrye.reactive:mutiny:3.3.2
- First command: `cd . && bin/hunt-fetch repos/mutiny io.smallrye.reactive:mutiny:3.3.2`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

io.smallrye.mutiny.helpers.queues: SpscArrayQueue, SpscLinkedArrayQueue, MpscLinkedQueue, Queues.get(n) (copies of JCTools / RxJava queues: respect the producer/consumer roles; compare with the first run's rxjava and jctools results), io.smallrye.mutiny.helpers.Subscriptions (add/produced/setIfEmpty/terminate on AtomicLong / AtomicReference), io.smallrye.mutiny.operators.multi.processors: UnicastProcessor, BroadcastProcessor (subscriber arrays), io.smallrye.mutiny.helpers.spies are test helpers (skip).
