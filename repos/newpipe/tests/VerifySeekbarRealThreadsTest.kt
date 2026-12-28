// Verifier's check of F1 without Lincheck and without the MethodHandle/VarHandle emulation of FindingSeekbarPreviewResetTest:
// the test calls the public, unmodified SeekbarPreviewThumbnailHolder.resetFrom (SeekbarPreviewThumbnailHolder.java:44-61),
// so every task runs on the executor thread that resetFrom itself creates (line 50), on real threads and real memory.
// The test finds those executor threads by name ("pool-N-thread-1", the JDK default thread factory) to join them, then
// asks getBitmapAt(0) which video's frame the preview shows: "b" is expected after resetFrom(A), resetFrom(B).
//
// free:  the two resets back to back, natural scheduling.
// gated: the main thread holds the monitor of seekbarPreviewData (read, not written, through reflection) while it calls
//        resetFrom(A) and resetFrom(B), until both tasks wait at line 66; the main thread of the app takes the same
//        monitor in getBitmapAt (line 234). This only delays both tasks before their first step, which a scheduler may
//        always do; the order in which they then run is left to the JVM.
import android.content.Context
import org.junit.Test
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHolder

class VerifySeekbarRealThreadsTest {
    private fun video(url: String): List<Frameset> =
        java.util.List.of(Frameset(java.util.List.of(url), 10, 10, 1, 1000, 1, 1))

    private fun poolThreads(): Set<Thread> {
        val group = Thread.currentThread().threadGroup
        val array = arrayOfNulls<Thread>(group.activeCount() + 32)
        val n = group.enumerate(array)
        val result = HashSet<Thread>()
        for (i in 0 until n) {
            val t = array[i]!!
            if (t.name.startsWith("pool-")) result.add(t)
        }
        return result
    }

    private val dataField = SeekbarPreviewThumbnailHolder::class.java.getDeclaredField("seekbarPreviewData")
        .apply { isAccessible = true }

    private fun twoResets(gated: Boolean, finishAFirst: Boolean = false): String {
        val context = Context()
        val holder = SeekbarPreviewThumbnailHolder()
        val before = poolThreads()
        val workers: Set<Thread>
        if (gated) {
            val data = dataField.get(holder)
            synchronized(data) {
                holder.resetFrom(context, video("a"))
                holder.resetFrom(context, video("b"))
                workers = poolThreads() - before
                check(workers.size == 2) { "expected 2 executor threads, found ${workers.size}" }
                val deadline = System.nanoTime() + 1_000_000_000L
                while (workers.any { it.state != Thread.State.BLOCKED } && System.nanoTime() < deadline) {
                    Thread.onSpinWait()
                }
            }
        } else {
            holder.resetFrom(context, video("a"))
            if (finishAFirst) (poolThreads() - before).forEach { it.join() }
            holder.resetFrom(context, video("b"))
            workers = poolThreads() - before
        }
        workers.forEach { it.join() }
        // An executor thread that had already ended is not in the set; it ended after its putAll (under the monitor).
        return holder.getBitmapAt(0).orElse(null)?.toString() ?: "none"
    }

    private fun histogram(label: String, n: Int, run: () -> String): Map<String, Int> {
        val counts = sortedMapOf<String, Int>()
        val start = System.nanoTime()
        for (i in 1..n) {
            val o = run()
            counts[o] = (counts[o] ?: 0) + 1
            if (i % 1000 == 0 || i == n) {
                println("$label: $i runs, ${(System.nanoTime() - start) / 1_000_000} ms: $counts")
                System.out.flush()
            }
        }
        return counts
    }

    @Test fun realThreads() {
        val control = histogram("control (B requested after A's executor thread ended)", 1_000) {
            twoResets(gated = false, finishAFirst = true)
        }
        val gated = histogram("gated (both tasks wait at line 66 first)", 3_000) { twoResets(gated = true) }
        val free = histogram("free (resetFrom(A); resetFrom(B))", 10_000) { twoResets(gated = false) }
        check(control.keys == setOf("b")) { "control: $control" }
        val wrong = (free.keys + gated.keys) - "b"
        check(wrong.isEmpty()) { "after resetFrom(A), resetFrom(B) the preview shows $wrong (gated=$gated, free=$free)" }
    }
}
