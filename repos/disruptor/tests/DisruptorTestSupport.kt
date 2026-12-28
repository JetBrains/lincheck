// LMAX Disruptor 4.0.0 — helpers shared by the tests of this directory.
import com.lmax.disruptor.EventFactory
import com.lmax.disruptor.EventTranslatorOneArg

/** The usual shape of a user event: a preallocated mutable object with plain fields. */
class IntEvent {
    @JvmField var value: Int = 0
}

object Events {
    val FACTORY: EventFactory<IntEvent> = EventFactory { IntEvent() }

    /** Stores the argument into the claimed event; values are never 0, so a default-valued event is detectable. */
    val SET: EventTranslatorOneArg<IntEvent, Int> = EventTranslatorOneArg { event, _, value -> event.value = value }
}
