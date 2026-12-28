// Conductor 3.33.3 (conductor-agentspan) — org.conductoross.conductor.ai.agentspan.runtime.service.AgentStreamRegistry:
// the per-execution event buffer behind `GET /api/agent/stream/{executionId}` ("Supports Last-Event-ID reconnection",
// docs/documentation/api/agents.md) and behind openStream, the in-process stream of embedded clients.
// send() takes the next id from an AtomicLong outside the buffer monitor and only then appends the event to the buffer
// and hands it to the subscribers inside the monitor. Two concurrent sends for one execution can therefore enter the
// buffer, and reach the subscribers, in the opposite order of their ids. A client that resumes from the id it saw
// last (getLastEventId(), "Last event ID delivered to the caller") never gets the event with the smaller id.
import org.conductoross.conductor.ai.agent.AgentEventStream
import org.conductoross.conductor.ai.agentspan.runtime.service.AgentStreamRegistry
import org.conductoross.conductor.common.metadata.agent.AgentSSEEvent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAgentStreamResumeTest {
    private val registry = AgentStreamRegistry()
    private var stream: AgentEventStream? = null

    /** An embedded client subscribes before any event (lastEventId = null: replay everything). */
    @Operation fun open() {
        stream = registry.openStream(EXECUTION, null)
    }

    /** A task-status callback publishes an event of the execution; returns the id the registry gave it. */
    @Operation fun send(): Long {
        val event = AgentSSEEvent()
        event.type = "thinking"
        registry.send(EXECUTION, event)
        return event.id
    }

    /**
     * The client reads one event and disconnects; the execution completes; the client reconnects with the id it saw
     * last, as the upstream test inProcessStreamReplaysAndThenCompletes does, and reads the replay up to the end.
     */
    @Operation fun resume(): String {
        val first = stream!!
        val event = first.nextEvent()
        val lastEventId = first.lastEventId
        first.close()
        registry.complete(EXECUTION)
        val again = registry.openStream(EXECUTION, lastEventId)
        val sb = StringBuilder("first=").append(event.id).append(" replay=[")
        var e = again.nextEvent()
        while (e != null) {
            sb.append(e.id).append(';')
            e = again.nextEvent()
        }
        return sb.append(']').toString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingAgentStreamResumeTest::open) }
                parallel {
                    thread { actor(FindingAgentStreamResumeTest::send) }
                    thread { actor(FindingAgentStreamResumeTest::send) }
                }
                post { actor(FindingAgentStreamResumeTest::resume) }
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
