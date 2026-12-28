// Selenium 4.55.0 (selenium-grid) — org.openqa.selenium.grid.distributor.local.LocalGridModel: the distributor's
// view of the nodes and their slots. Every operation runs under the write lock of a fair ReentrantReadWriteLock
// (LocalGridModel.java:64) over a ConcurrentHashMap-backed set of immutable NodeStatus objects; reserve and amend
// replace a node's NodeStatus by a rewritten copy (lines 324-365, 433-478, 534-553).
//
// One node, UP, with two free slots. The operations are the distributor's calls: reserve a slot
// (LocalDistributor.reserveSlot), record the created session or give the reservation back (setSession with a
// session or with null), release a slot when its session closes (the SessionClosedEvent listener, line 74),
// drain the node (the NodeDrainStarted listener, line 73), and a snapshot of the model.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openqa.selenium.grid.data.Availability
import org.openqa.selenium.grid.data.NodeId
import org.openqa.selenium.grid.data.NodeStatus
import org.openqa.selenium.grid.data.Session
import org.openqa.selenium.grid.data.Slot
import org.openqa.selenium.grid.data.SlotId
import org.openqa.selenium.grid.distributor.local.LocalGridModel
import org.openqa.selenium.remote.SessionId
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The model with one UP node of two free slots; fixed ids, so nothing random enters the hash codes. */
open class GridModelUnderTest {
    val nodeId = NodeId(UUID(0L, 7L))
    val slotA = SlotId(nodeId, UUID(0L, 2L))
    val slotB = SlotId(nodeId, UUID(0L, 3L))
    private val sessionA = Session(SessionId("sa"), NODE_URI, CHROME, CHROME, Instant.EPOCH)
    private val sessionB = Session(SessionId("sb"), NODE_URI, CHROME, CHROME, Instant.EPOCH)
    val model = LocalGridModel(DroppingEventBus())

    init {
        val slots = java.util.Set.of(Slot(slotA, CHROME, Instant.EPOCH, null), Slot(slotB, CHROME, Instant.EPOCH, null))
        model.add(
            NodeStatus(nodeId, NODE_URI, 2, slots, Availability.UP, Duration.ofSeconds(60), Duration.ofSeconds(300),
                "4.55.0", java.util.Map.of())
        )
        model.setAvailability(nodeId, Availability.UP) // add() registers a node as DOWN (line 146)
    }

    fun slot(i: Int): SlotId = if (i == 2) slotB else slotA
    fun session(i: Int): Session = if (i == 2) sessionB else sessionA

    /** Availability, then each slot as "-" (free), "R" (reserved) or its session id, e.g. "UP:R,sb". */
    fun describe(): String {
        val sb = StringBuilder()
        for (node in model.snapshot) {
            sb.append(node.availability.name).append(':')
            appendSlot(sb, node, slotA)
            sb.append(',')
            appendSlot(sb, node, slotB)
        }
        return sb.toString()
    }

    private fun appendSlot(sb: StringBuilder, node: NodeStatus, id: SlotId) {
        for (s in node.slots) {
            if (s.id == id) {
                val session: Session? = s.session
                if (session == null) sb.append('-')
                else if (session.id.toString() == "reserved") sb.append('R')
                else sb.append(session.id.toString())
            }
        }
    }

    companion object {
        init {
            silenceLogging()
            // Loads and links everything once outside the checkers (streams, String.format, the data classes).
            val warm = object : GridModelUnderTest() {}
            check(warm.model.reserve(warm.slotA))
            warm.model.setSession(warm.slotA, warm.session(1))
            warm.model.release(warm.session(1).id)
            warm.model.setAvailability(warm.nodeId, Availability.DRAINING)
            check(warm.describe() == "DRAINING:-,-") { warm.describe() }
        }
    }
}

@Param(name = "slot", gen = IntGen::class, conf = "1:2")
class LocalGridModelTest : GridModelUnderTest() {
    @Operation fun reserve(@Param(name = "slot") i: Int): Boolean = model.reserve(slot(i))
    @Operation fun setSession(@Param(name = "slot") i: Int) = model.setSession(slot(i), session(i))
    @Operation fun giveBack(@Param(name = "slot") i: Int) = model.setSession(slot(i), null)
    @Operation fun release(@Param(name = "slot") i: Int) = model.release(session(i).id)
    @Operation fun drain() = model.setAvailability(nodeId, Availability.DRAINING)
    @Operation fun snapshot(): String = describe()

    // The critical sections scan HashMap tables of 16 buckets (the slot sets, the stream over the nodes) several
    // times; with the default loop detection (a forced switch after 10 iterations, a hang after 50) each scan
    // forces a switch to the thread waiting for the lock, whose AQS.acquire loop then crosses the bound and the
    // classic checker reports a hang that is not there (tests/ToolGapLockedHashScanHangTest.kt).
    private fun options() = LincheckSettings {
        modelChecking { loopDetection { loopIterationsBeforeThreadSwitch = 100; loopBound = 1000 } }
        scenarioGeneration {
            // Lock-heavy and slow under the classic checker: 1000 invocations of one scenario take most of 120 s.
            randomScenarios = 4
            invocationsPerScenario = 150
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // Both threads reserve the same slot: exactly one may get it.
            addCustomScenario {
                parallel {
                    thread { actor(LocalGridModelTest::reserve, 1); actor(LocalGridModelTest::setSession, 1) }
                    thread { actor(LocalGridModelTest::reserve, 1); actor(LocalGridModelTest::snapshot) }
                }
                post { actor(LocalGridModelTest::snapshot) }
            }
            // A reservation against a drain and a release of the other slot.
            addCustomScenario {
                initial { actor(LocalGridModelTest::reserve, 2); actor(LocalGridModelTest::setSession, 2) }
                parallel {
                    thread { actor(LocalGridModelTest::reserve, 1); actor(LocalGridModelTest::release, 2) }
                    thread { actor(LocalGridModelTest::drain); actor(LocalGridModelTest::reserve, 2) }
                }
                post { actor(LocalGridModelTest::snapshot) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
