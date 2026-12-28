// Verifier's reproducer for F1 with real threads and no Lincheck (selenium-grid 4.55.0).
// One thread calls SessionSlot.execute(command) in a loop, as LocalNode.executeWebDriverCommand does on request
// threads (LocalNode.java:852). The other thread starts a session in the slot and stops it, again and again, as
// LocalNode.newSession and the session cache's removal listener do (SessionSlot.java:105-112, 191-216, 148-174).
// execute() reads the volatile currentSession at line 178 and again at line 182; stop() stores null at line 166.
// The method fails when execute() throws NullPointerException, which no sequential order produces.
import org.junit.Test
import org.openqa.selenium.NoSuchSessionException
import org.openqa.selenium.grid.node.local.SessionSlot
import org.openqa.selenium.remote.http.HttpMethod
import org.openqa.selenium.remote.http.HttpRequest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class VerifySessionSlotRealThreadsTest {
    @Test fun realThreads() {
        silenceLogging()
        val s1 = FakeSession("s1")
        val s2 = FakeSession("s2")
        val slot = SessionSlot(DroppingEventBus(), CHROME, FakeFactory(s1, s2))
        val request = sessionRequest("s1")
        val command = HttpRequest(HttpMethod.GET, "/session/s1/url")
        val done = AtomicBoolean(false)
        var ok = 0L
        var noSession = 0L
        val npe = AtomicLong()
        var firstNpe: Throwable? = null
        var rounds = 0
        val budgetNanos = 60_000_000_000L
        val start = System.nanoTime()

        val requests = thread {
            while (!done.get()) {
                try {
                    if (slot.execute(command) === s1.response) ok++
                } catch (e: NoSuchSessionException) {
                    noSession++
                } catch (e: NullPointerException) {
                    if (firstNpe == null) firstNpe = e
                    npe.incrementAndGet()
                }
            }
        }
        // Ends after the time budget, 2 million rounds, or 1000 NullPointerExceptions.
        val lifecycle = thread {
            while (rounds < 2_000_000 && npe.get() < 1000 && System.nanoTime() - start < budgetNanos) {
                check(slot.tryReserve(CHROME)) { "slot still reserved" }
                check(slot.apply(request).isRight) { "session not created" }
                slot.stop()
                rounds++
            }
            done.set(true)
        }
        lifecycle.join()
        requests.join()

        val seconds = (System.nanoTime() - start) / 1e9
        val npes = npe.get()
        println("rounds=$rounds seconds=%.1f execute: s1=$ok NoSuchSessionException=$noSession NullPointerException=$npes"
            .format(seconds))
        firstNpe?.printStackTrace(System.out)
        check(npes == 0L) { "SessionSlot.execute threw NullPointerException $npes times in $rounds start/stop rounds" }
    }
}
