// ThingsBoard master @03fddb46 — TbActorMailbox (common/actor), the mailbox of every ThingsBoard actor:
// two ConcurrentLinkedQueues (high and normal priority) and the AtomicBoolean flags busy, ready and
// destroyInProgress decide which thread runs processMailbox() on the dispatcher's executor (TbActorMailbox.java:95-168),
// and destroy() drains the queues into onTbActorStopped (lines 225-246).
// Built directly with a recording executor (ActorSupport.kt): the test threads run the queued tasks, so they play the
// dispatcher's pool threads. The constructor queues the init task (initActor), as DefaultTbActorSystem does
// (DefaultTbActorSystem.java:103-105); a work() runs it, so tells may also race with the initialisation.
// Checked after the scenario (all queued tasks run): every message told to the mailbox was processed by the actor or
// handed to onTbActorStopped, exactly once.
package org.thingsboard.server.actors

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicIntegerArray

@Param(name = "v", gen = IntGen::class, conf = "2:4")
class TbActorMailboxTest {
    companion object {
        init { warmUpMailbox() }
    }

    private val delivery = Delivery()
    private val told = AtomicIntegerArray(8)
    private val executor = ManualExecutor()
    private val stopRequested = AtomicBoolean()
    private val mailbox = newMailbox(delivery, executor).also { it.initActor() }

    @Operation fun tell(@Param(name = "v") v: Int) {
        told.incrementAndGet(v)
        mailbox.tell(TestMsg(v, delivery))
    }

    @Operation fun tellHigh(@Param(name = "v") v: Int) {
        told.incrementAndGet(v)
        mailbox.tellWithHighPriority(TestMsg(v, delivery))
    }

    /** A dispatcher thread: runs every queued task. */
    @Operation fun work() = executor.runAll()

    /**
     * DefaultTbActorSystem.stop(actorId) removes the mailbox from its map before calling destroy(null), so destroy
     * runs once per mailbox (DefaultTbActorSystem.java:198-201).
     */
    @Operation fun stop() {
        if (stopRequested.compareAndSet(false, true)) mailbox.destroy(null)
    }

    @Validate fun everyMessageDeliveredOnce() {
        executor.runAll()
        for (v in 0 until 8) {
            check(told.get(v) == delivery.processed.get(v) + delivery.stopped.get(v)) {
                "message $v: told ${told.get(v)} times; " + delivery.describe(told)
            }
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            minimizeFailedScenario = false
            randomScenarios = 10
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
