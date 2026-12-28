# Lead verification — apache/skywalking, library-datacarrier-queue 10.1.0 and apm-datacarrier 8.8.1

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests and the logs.
Scope note: `buffer.Buffer` (F1, F2) left the OAP server in 9.7.0; it is in `library-datacarrier-queue` 8.9.0–9.6.0
and still in the agent repository apache/skywalking-java. F3 and F4 are in 10.1.0.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `Buffer.save` returns `true` for more elements than the ring holds | Confirmed: BUG-SC (check-then-act on a plain slot, index wraps). Applies to releases up to 9.6.0 and to skywalking-java. | Source excerpt in the report against `sources/…/buffer/Buffer.java`; classic trace read. |
| F2 `Buffer` hands elements over through plain array slots | Confirmed for the default-value outcome: BUG-JMM-WEAK (unsafe publication; plain store of the element's field, plain store of the slot, plain loads on the other side). The other two outcome groups are JMM-SPEC-ONLY, as the agent says. | Agent's graph description; the shape is the message-passing litmus (`repos/_model`), allowed by JAM21 and the Arm model. |
| F3 `ConsumerPoolFactory.get` returns null during a concurrent `createIfAbsent` | Confirmed: BUG-SC (`HashMap` read without the lock while a `put` resizes). Weak contract, low impact. | Source excerpt; classic log. |
| F4 `close()` right after `begin()` is lost | Confirmed: BUG-SC. `ConsumerThread.run()` sets `running = true` itself, overwriting an earlier `shutdown()`. Real threads: 196 of 200 runs. | `out/logs/FindingLostShutdownTest.stress.log`; source excerpt. |
