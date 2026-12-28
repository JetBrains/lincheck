package hunt;

import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.EventTranslatorOneArg;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.Sequence;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/**
 * Single-producer RingBuffer of one slot, no gating sequence yet.
 * Producer: tryPublishEvent(1); hasAvailableCapacity(1); tryPublishEvent(2).
 * Joiner:   addGatingSequences(gate).
 * r1 = "the second event was published" (it reuses the slot of event 0),
 * r2 = "the gate ended at -1" (the joined consumer still has to read event 0).
 * Both true: the producer wrapped past the new gating sequence and overwrote event 0.
 */
@JCStressTest
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "event 0 overwritten although the new gating sequence is at -1")
@Outcome(expect = Expect.ACCEPTABLE, desc = "the producer respected the new gating sequence")
@State
public class DisruptorAddGatingCapacityCheck {
    static final class Event { int value; }
    static final EventTranslatorOneArg<Event, Integer> SET = (event, sequence, value) -> event.value = value;

    private final RingBuffer<Event> ring = RingBuffer.createSingleProducer(Event::new, 1, new BusySpinWaitStrategy());
    private final Sequence gate = new Sequence();

    @Actor
    public void producer(ZZ_Result r) {
        ring.tryPublishEvent(SET, 1);
        ring.hasAvailableCapacity(1);
        r.r1 = ring.tryPublishEvent(SET, 2);
    }

    @Actor
    public void joiner() {
        ring.addGatingSequences(gate);
    }

    @Arbiter
    public void arbiter(ZZ_Result r) {
        r.r2 = gate.get() == -1;
    }
}
