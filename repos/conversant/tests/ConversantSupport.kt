// Conversant Disruptor 1.2.21 — shared helpers of the tests.
import com.conversantmedia.util.concurrent.ConcurrentStack
import com.conversantmedia.util.concurrent.DisruptorBlockingQueue
import com.conversantmedia.util.concurrent.MPMCBlockingQueue
import com.conversantmedia.util.concurrent.MultithreadConcurrentQueue
import com.conversantmedia.util.concurrent.PushPullBlockingQueue
import com.conversantmedia.util.concurrent.PushPullConcurrentQueue

/**
 * Runs every tested class once on the plain JVM before Lincheck starts, so that class initialisation
 * (`ContendedAtomicLong.CACHE_LINE` reads a system property; the `SpinPolicy` switch of the blocking queues and the
 * stack reads a synthetic `$SwitchMap$` array) happens outside the explored executions.
 * Every object under test is still created by the test class constructor, inside the explored execution.
 */
object ConversantWarmUp {
    init {
        val m = MultithreadConcurrentQueue<Int>(2); m.offer(1); m.peek(); m.poll(); m.poll()
        val p = PushPullConcurrentQueue<Int>(2); p.offer(1); p.peek(); p.poll(); p.poll()
        val d = DisruptorBlockingQueue<Int>(2); d.offer(1); d.offer(2); d.peek(); d.remove(2); d.poll(); d.poll()
        val pb = PushPullBlockingQueue<Int>(2); pb.offer(1); pb.peek(); pb.poll(); pb.poll()
        val v = MPMCBlockingQueue<Int>(2); v.offer(1); v.peek(); v.poll(); v.poll()
        val s = ConcurrentStack<Int>(2); s.push(1); s.peek(); s.pop(); s.pop()
    }

    fun ensure() {}
}
