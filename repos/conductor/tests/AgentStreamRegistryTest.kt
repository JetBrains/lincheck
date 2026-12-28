// Conductor 3.33.3 (conductor-agentspan) — AgentStreamRegistry.openStream against concurrent send():
// "Registration and buffer replay share the buffer monitor with send; this prevents an event from falling into the gap
// between replaying old events and subscribing for new ones" (AgentStreamRegistry.java:109-110).
// One sender (so the ids follow the buffer order), one client that opens a stream with lastEventId = null while an
// event is being sent. After the execution completes, the stream must have delivered every event exactly once, in order.
// (A first version also ran `send(); send() || open()` with 5000 invocations: every checker timed out after 120 s.)
import org.conductoross.conductor.ai.agent.AgentEventStream
import org.conductoross.conductor.ai.agentspan.runtime.service.AgentStreamRegistry
import org.conductoross.conductor.common.metadata.agent.AgentSSEEvent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class AgentStreamRegistryTest {
    private val registry = AgentStreamRegistry()
    private var stream: AgentEventStream? = null

    @Operation fun open() {
        stream = registry.openStream(EXECUTION, null)
    }

    @Operation fun send(): Long {
        val event = AgentSSEEvent()
        event.type = "thinking"
        registry.send(EXECUTION, event)
        return event.id
    }

    /** Completes the execution and reads the opened stream to its end; returns the ids it delivered. */
    @Operation fun drain(): String {
        registry.complete(EXECUTION)
        val s = stream!!
        val sb = StringBuilder("[")
        var e = s.nextEvent()
        while (e != null) {
            sb.append(e.id).append(';')
            e = s.nextEvent()
        }
        return sb.append(']').toString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            addCustomScenario {
                initial { actor(AgentStreamRegistryTest::send) }
                parallel {
                    thread { actor(AgentStreamRegistryTest::send) }
                    thread { actor(AgentStreamRegistryTest::open) }
                }
                post { actor(AgentStreamRegistryTest::drain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        const val EXECUTION = "agent-execution-1"
    }
}
