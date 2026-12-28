# Lead verification — akka/akka-core, akka-actor_2.13 2.8.8

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs and the litmus files.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 `Props.actorClass()` can return `null` to a second thread | Reclassified: JMM-SPEC-ONLY, not counted. The method reads the plain field `_cachedActorClass` twice (`if (f eq null) f = …; f`); the failing execution needs the second read to return an older value than the first. JAM21 allows that for two plain reads, but no CPU produces it, so only a compiler that reorders the two loads could. It is the textbook broken form of the racy single-check idiom, and worth fixing by reading the field once into a local. | herd files re-run: `CorrPlain` Sometimes, `CorrVolatile` Never, `PropsRacyCache` Sometimes, `PropsRacyCacheArm` Never; statuses of the logs (`classic` PASS, `sc` PASS, `jmm` FAIL). The source lines were not re-read by the lead. |
| F2 `AbstractBoundedNodeQueue.isEmpty()` returns `true` although the queue holds an element throughout the call | Agreed: real (all three checkers fail), by design — the method has no Javadoc, its sibling documents "true if queue was empty at some point in the past", and Akka's own use tolerates it. Listed under "Real, and allowed by the documentation". | Statuses of the three logs. |
| No new tool gap | — | — |
