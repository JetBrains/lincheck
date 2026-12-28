# Brief: apache/pekko (second run)

You are one agent of the second run of a bug hunt that tests the concurrent data structures of open-source JVM
repositories with Lincheck's experimental model checker under the relaxed Java memory model.

1. Read `./GUIDE.md`, `./GUIDE-ADDENDUM.md` and `./GUIDE-RUN2.md` completely before
   doing anything else. `GUIDE-RUN2.md` wins where they differ, then the addendum.
2. Look at the reference examples: `./repos/jctools/` (RESULT.md, tests/, jcstress/, herd/), and an
   explanation with its state story: `./site/content/explanations/F01.md`, `./stories/F01.json`.
3. Do the work for your repository and write the deliverables of `GUIDE-RUN2.md` §3 into
   `./repos/pekko/`. Work only inside that directory.

## Your repository
- GitHub: apache/pekko (1679 stars on 2026-12-08)
- Directory: `./repos/pekko/`
- Artifacts: org.apache.pekko:pekko-actor_2.13:1.7.1
- First command: `cd . && bin/hunt-fetch repos/pekko org.apache.pekko:pekko-actor_2.13:1.7.1`
- JDK 17 (the default); switch to JDK 21 only if the class files need it.

## Starting points
Recalled from general knowledge of the project, NOT verified: confirm every class and method against the
fetched sources before writing a test.

The Apache fork of Akka 2.6 (the first run tested akka-actor 2.8.8 and confirmed no finding there). Use the newest 1.x for Scala 2.13 (2.0.0 if its 2.13 artifact loads). org.apache.pekko.dispatch: AbstractNodeQueue (MPSC, single consumer), AbstractBoundedNodeQueue (Unsafe putOrdered), Mailbox status bits; org.apache.pekko.util: Index / ConcurrentMultiMap, Switch, org.apache.pekko.pattern.CircuitBreaker (state transitions; scheduler: avoid), org.apache.pekko.dispatch.affinity.AffinityPool's queues. Look for code that differs from Akka.
