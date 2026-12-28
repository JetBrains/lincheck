// RxJava 3.1.12 — isEmpty() / size() of the two SPSC queues, called by the consumer thread
// (the thread whose own polls cannot race with the observation).
// SimpleQueue.isEmpty(): "Returns true if the queue is empty."
// SpscLinkedArrayQueue.size(): "Returns the number of elements in the queue."
import io.reactivex.rxjava3.operators.SpscArrayQueue
import io.reactivex.rxjava3.operators.SpscLinkedArrayQueue
import org.jetbrains.lincheck.datastructures.Operation

// Capacity 8: the random scenarios never fill the queue, so the store-buffering finding of
// SpscArrayQueueTest (offer() == false) cannot interfere here.
class SpscArrayQueueIsEmptyTest : RxQueueTestBase() {
    private val q = SpscArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty
}

class SpscLinkedArrayQueueSizeTest : RxQueueTestBase() {
    private val q = SpscLinkedArrayQueue<Int>(8)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty
    @Operation(nonParallelGroup = "consumer") fun size(): Int = q.size()
}
