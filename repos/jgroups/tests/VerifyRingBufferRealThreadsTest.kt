// Verifier's reproducer for F1 with real threads and no Lincheck: two producers offer() and the single consumer
// poll()s a ConcurrentBlockingRingBuffer as fast as they can. Every poll() of a full buffer opens the window between
// size.getAndUpdate(DECR) and array.set(ri, null) (ConcurrentBlockingRingBuffer.java:151, 156).
// The run ends after a time budget or when the consumer stops receiving; then all threads are joined and the
// quiescent buffer is checked: with no offer() in flight, size() > 0 together with poll() == null is corrupted state.
// The method fails when that state (lost elements, wedged buffer) is reached.
import org.jgroups.util.ConcurrentBlockingRingBuffer
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class VerifyRingBufferRealThreadsTest {
    private fun stress(capacity: Int, budgetMillis: Long): String? {
        val q = ConcurrentBlockingRingBuffer<Int>(capacity)
        val stop = AtomicBoolean(false)
        val accepted = AtomicLong()
        val progress = AtomicLong()
        var received = 0L
        val producers = List(2) {
            thread {
                var n = 0L
                while (!stop.get()) if (q.offer(1)) n++
                accepted.addAndGet(n)
            }
        }
        val consumer = thread {
            var n = 0L
            while (!stop.get()) if (q.poll() != null) progress.lazySet(++n)
            received = n
        }
        val start = System.nanoTime()
        var last = -1L
        var lastChange = start
        while (true) {
            Thread.sleep(100)
            val now = System.nanoTime()
            val p = progress.get()
            if (p != last) { last = p; lastChange = now } else if (now - lastChange > 2_000_000_000L) break
            if (now - start > budgetMillis * 1_000_000L) break
        }
        stop.set(true)
        producers.forEach { it.join() }
        consumer.join()
        val seconds = (System.nanoTime() - start) / 1e9
        // Quiescent: no offer() in flight; the main thread is now the only consumer.
        val sizeAfter = q.size
        val contents = q.contents().toString()
        var left = 0L
        while (q.poll() != null) left++
        val sizeAfterPoll = q.size
        val offerAfter = q.offer(2)
        val line = "capacity=$capacity seconds=%.1f accepted=${accepted.get()} received=$received ".format(seconds) +
            "quiescent: size=$sizeAfter contents=$contents pollable=$left size_after_polls=$sizeAfterPoll " +
            "offer_after=$offerAfter undeliverable=${accepted.get() - received - left}"
        println(line)
        return if (sizeAfterPoll > 0 || accepted.get() != received + left) line else null
    }

    @Test fun realThreads() {
        val bad = listOfNotNull(stress(1, 20_000), stress(16, 20_000))
        check(bad.isEmpty()) { "ring buffer corrupted:\n" + bad.joinToString("\n") }
    }
}
