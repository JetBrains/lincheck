package hunt;

import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.EventTranslatorOneArg;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.Sequence;
import com.lmax.disruptor.SequenceBarrier;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Single-producer RingBuffer of two slots holding one event, one gating (consumer) sequence.
 * Consumer: poll(); poll().  Producer: tryPublishEvent(2); tryPublishEvent(3).
 * r1 = "the second poll found nothing published", r2 = "the second tryPublishEvent found the ring full".
 * Both true has no sequential explanation: the second poll ran after the first one freed a slot and before
 * event 2 was published, so the ring held at most one event when event 3 was offered.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "poll saw empty and tryPublishEvent saw full: not linearizable")
@Outcome(expect = Expect.ACCEPTABLE, desc = "linearizable")
@State
public class DisruptorSingleProducerOfferFull {
    static final class Event { int value; }
    static final EventTranslatorOneArg<Event, Integer> SET = (event, sequence, value) -> event.value = value;

    private final RingBuffer<Event> ring = RingBuffer.createSingleProducer(Event::new, 2, new BusySpinWaitStrategy());
    private final SequenceBarrier barrier = ring.newBarrier();
    private final Sequence consumed = new Sequence();
    {
        ring.addGatingSequences(consumed);
        ring.tryPublishEvent(SET, 1);
    }

    /** The manual consumer of the RingBuffer.get Javadoc; 0 stands for "nothing published". */
    private int poll() {
        long next = consumed.get() + 1;
        if (barrier.getCursor() < next) return 0;
        int value = ring.get(next).value;
        consumed.set(next);
        return value;
    }

    @Actor
    public void consumer(ZZ_Result r) {
        poll();
        r.r1 = poll() == 0;
    }

    @Actor
    public void producer(ZZ_Result r) {
        ring.tryPublishEvent(SET, 2);
        r.r2 = !ring.tryPublishEvent(SET, 3);
    }
}
