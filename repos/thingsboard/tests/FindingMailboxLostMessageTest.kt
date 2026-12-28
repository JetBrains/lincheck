// ThingsBoard master @03fddb46 — TbActorMailbox: a message told while the actor is being stopped is neither
// processed nor handed to onTbActorStopped. enqueue() checks destroyInProgress and adds the message afterwards
// (TbActorMailbox.java:96-102); if the destroy task drains the queues (lines 232-241) in between, the message stays
// in a queue that nobody reads: ready is false, so tryProcessQueue() schedules nothing (line 121).
package org.thingsboard.server.actors

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicIntegerArray

class FindingMailboxLostMessageTest {
    companion object {
        init { warmUpMailbox() }
    }

    private val delivery = Delivery()
    private val told = AtomicIntegerArray(8)
    private val executor = ManualExecutor()
    private val mailbox = newMailbox(delivery, executor).also { it.initActor() }

    /** A sender that still holds the actor's reference (TbActorRef.tell). */
    @Operation fun tell(v: Int) {
        told.incrementAndGet(v)
        mailbox.tell(TestMsg(v, delivery))
    }

    /** DefaultTbActorSystem.stop(actorId): removes the mailbox from the map, then destroy(null) (lines 198-201). */
    @Operation fun stop() = mailbox.destroy(null)

    /** A dispatcher thread: runs every queued task. */
    @Operation fun work() = executor.runAll()

    /** After the scenario: run what is left on the dispatcher, then report where each message went. */
    @Operation fun report(): String {
        executor.runAll()
        return delivery.describe(told)
    }

    // The actor is initialised (initial work() runs the init task). One thread tells message 2 while another stops
    // the actor and runs the dispatcher. In every order the message ends processed (told first) or stopped (told
    // after destroy started).
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingMailboxLostMessageTest::work) }
                parallel {
                    thread { actor(FindingMailboxLostMessageTest::tell, 2) }
                    thread { actor(FindingMailboxLostMessageTest::stop); actor(FindingMailboxLostMessageTest::work) }
                }
                post { actor(FindingMailboxLostMessageTest::report) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
