// Selenium 4.55.0 (selenium-grid) — org.openqa.selenium.grid.node.local.SessionSlot: one browser slot of a Node.
// Reservation is a CAS on an AtomicBoolean (tryReserve/release), the running session a volatile field
// (SessionSlot.java:70-71: "volatile ensures memory visibility across threads when session is set after reservation").
//
// The operations follow how LocalNode drives a slot:
// - start = LocalNode.newSession for this slot: tryReserve, apply (the factory creates the session), release on
//   failure (LocalNode.java:569, 585, 618, 676);
// - stop  = the Caffeine removal listener of the session (LocalNode.stopTimedOutSession, line 386): once per started
//   session, never while the same slot is being started, so start and stop share a non-parallel group;
// - execute = LocalNode.executeWebDriverCommand (line 852): any request thread, at any time.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openqa.selenium.NoSuchSessionException
import org.openqa.selenium.grid.node.local.SessionSlot
import org.openqa.selenium.remote.http.HttpMethod
import org.openqa.selenium.remote.http.HttpRequest

/** One slot, two sessions it can run, and the requests and command the operations use. */
open class SlotUnderTest {
    val s1 = FakeSession("s1")
    val s2 = FakeSession("s2")
    val slot = SessionSlot(DroppingEventBus(), CHROME, FakeFactory(s1, s2))
    private val request1 = sessionRequest("s1")
    private val request2 = sessionRequest("s2")
    private val command = HttpRequest(HttpMethod.GET, "/session/s/url")

    fun doStart(which: Int): String {
        if (!slot.tryReserve(CHROME)) return "busy"
        val created = slot.apply(if (which == 2) request2 else request1)
        if (created.isLeft) {
            slot.release()
            return "failed"
        }
        return "started"
    }

    /** Which session the command reached, or the exception the slot threw. */
    fun doExecute(): String =
        try {
            val response = slot.execute(command)
            if (response === s1.response) "s1" else if (response === s2.response) "s2" else "other"
        } catch (e: NoSuchSessionException) {
            "NoSuchSessionException"
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }

    fun doStop(): String =
        try {
            slot.stop()
            "stopped"
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }

    companion object {
        init {
            silenceLogging()
            // Loads and links everything once outside the checkers: ServiceLoader, SecureRandom (UUIDs), the JSON
            // writer and its class-value caches (stop() serialises a SessionClosedEvent), String.format.
            val warm = object : SlotUnderTest() {}
            check(warm.doStart(1) == "started" && warm.doExecute() == "s1" && warm.doStop() == "stopped")
            check(warm.doExecute() == "NoSuchSessionException" && warm.doStart(2) == "started")
        }
    }
}

@Param(name = "session", gen = IntGen::class, conf = "1:2")
class SessionSlotTest : SlotUnderTest() {
    @Operation(nonParallelGroup = "lifecycle") fun start(@Param(name = "session") which: Int): String = doStart(which)
    @Operation(nonParallelGroup = "lifecycle") fun stop(): String = doStop()
    @Operation fun execute(): String = doExecute()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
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
