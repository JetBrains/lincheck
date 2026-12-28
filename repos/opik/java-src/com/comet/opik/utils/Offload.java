// STUB of upstream apps/opik-backend/src/main/java/com/comet/opik/utils/Offload.java (comet-ml/opik@25d8c05d):
// only the two methods AsyncUtils' setRequestContext(..) calls, so that AsyncUtils compiles on JDK 17 (the real class
// builds a virtual-thread scheduler with Thread.ofVirtual(), a JDK 21 API). usingClickHouseFuture(..), the method
// under test, does not use Offload.
package com.comet.opik.utils;

import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

public final class Offload {

    private static final Object ORIGINAL_SCHEDULER = new Object();

    private Offload() {
    }

    public static Context originalOn(Context context, Scheduler scheduler) {
        return context.put(ORIGINAL_SCHEDULER, scheduler);
    }

    public static Scheduler virtualThreads() {
        return Schedulers.boundedElastic();
    }
}
