package hunt;

import com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicReference;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.II_Result;

/**
 * ConcurrentLinkedHashMap 1.4.2, capacity 1, holding key 2 (drained, status IDLE).
 * writer: put(4, 7) -- queues an AddTask, drainStatus.lazySet(REQUIRED), tryLock (ConcurrentLinkedHashMap.java:401-405).
 * drainer: the drain a reader starts once its read buffer is due (drainOnReadIfNeeded -> tryToDrainBuffers,
 *   lines 387-393, 412-421), entered directly through the package-private tryToDrainBuffers(): tryLock,
 *   lazySet(PROCESSING), drain the (empty) read buffers with lazySets, poll the write buffer, CAS(PROCESSING, IDLE).
 * arbiter: get(2) (drains when the status is REQUIRED), then
 *   r1 = number of keys present (2 and 4) -- capacity 1, so 1 once the writer's task has been applied;
 *   r2 = 1 if, before that get, the status was IDLE while a write task was still queued.
 * Under any interleaving a task queued after the drainer's last poll leaves the status REQUIRED, so the arbiter's
 * get applies it and evicts: "1, 0". "2, 1" means the writer's REQUIRED store was overwritten by the drainer's
 * older PROCESSING store (store -> load reordering in the drainer) and the get did not drain.
 */
@JCStressTest
@Outcome(id = "1, 0", expect = Expect.ACCEPTABLE, desc = "task applied (by the writer, the drainer, or the arbiter's get)")
@Outcome(id = "2, 1", expect = Expect.ACCEPTABLE_INTERESTING, desc = "drain signal lost: IDLE with a queued task, two entries in a map of capacity 1")
@Outcome(expect = Expect.ACCEPTABLE_INTERESTING, desc = "other")
@State
public class ClhmDrainLostReader {
    static final MethodHandle TRY_TO_DRAIN;
    static final Field DRAIN_STATUS;
    static final Field WRITE_BUFFER;
    static {
        try {
            Method m = ConcurrentLinkedHashMap.class.getDeclaredMethod("tryToDrainBuffers");
            m.setAccessible(true);
            TRY_TO_DRAIN = MethodHandles.lookup().unreflect(m);
            DRAIN_STATUS = ConcurrentLinkedHashMap.class.getDeclaredField("drainStatus");
            DRAIN_STATUS.setAccessible(true);
            WRITE_BUFFER = ConcurrentLinkedHashMap.class.getDeclaredField("writeBuffer");
            WRITE_BUFFER.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    final ConcurrentLinkedHashMap<Integer, Integer> map =
        new ConcurrentLinkedHashMap.Builder<Integer, Integer>().maximumWeightedCapacity(1).build();
    { map.put(2, 5); }

    @Actor
    public void writer() {
        map.put(4, 7);
    }

    @Actor
    public void drainer() {
        try {
            TRY_TO_DRAIN.invokeExact(map);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    @Arbiter
    public void check(II_Result r) {
        try {
            boolean idle = "IDLE".equals(String.valueOf(((AtomicReference<?>) DRAIN_STATUS.get(map)).get()));
            boolean queued = !((Queue<?>) WRITE_BUFFER.get(map)).isEmpty();
            r.r2 = (idle && queued) ? 1 : 0;
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
        map.get(2);
        r.r1 = (map.containsKey(2) ? 1 : 0) + (map.containsKey(4) ? 1 : 0);
    }
}
