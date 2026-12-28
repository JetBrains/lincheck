package hunt;

import org.apache.kafka.clients.consumer.internals.WakeupTrigger;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.ZZ_Result;

import java.util.concurrent.CompletableFuture;

/**
 * NOT COMPILED, NOT RUN (scout mode forbids jcstress runs): a hardware reproducer for the lead agent.
 *
 * One blocking consumer call as AsyncKafkaConsumer.commitSync makes it (setActiveTask, wait for the future,
 * clearTask in finally) against one WakeupTrigger.wakeup(); afterwards the next blocking call is made.
 * r1 = "the first call ended with WakeupException", r2 = "the next call ended with WakeupException".
 * The first call can only end through the wakeup (nothing else completes its future), so r1 is always true;
 * "true, true" means that the single wakeup() raised WakeupException in two calls.
 * Unlike the Lincheck scenario, the application actor really parks in CompletableFuture.get(), so the waking
 * thread unparks it from inside WakeupTrigger's update function, before getAndUpdate's compare-and-set.
 */
@JCStressTest
@Outcome(id = "true, false", expect = Expect.ACCEPTABLE, desc = "one wakeup(), one WakeupException")
@Outcome(id = "true, true", expect = Expect.ACCEPTABLE_INTERESTING, desc = "one wakeup(), WakeupException in two calls")
@Outcome(expect = Expect.FORBIDDEN, desc = "the first call returned without a wakeup")
@State
public class KafkaWakeupTriggerDoubleWakeup {
    private final WakeupTrigger trigger = new WakeupTrigger();

    @Actor
    public void application(ZZ_Result r) {
        CompletableFuture<String> first = new CompletableFuture<>();
        boolean wokenUp = false;
        try {
            trigger.setActiveTask(first);
            first.get();
        } catch (Exception e) {
            wokenUp = true;
        } finally {
            trigger.clearTask();
        }
        r.r1 = wokenUp;
    }

    @Actor
    public void waker() {
        trigger.wakeup();
    }

    @Arbiter
    public void nextCall(ZZ_Result r) {
        CompletableFuture<String> second = new CompletableFuture<>();
        trigger.setActiveTask(second);
        r.r2 = second.isCompletedExceptionally();
        trigger.clearTask();
    }
}
