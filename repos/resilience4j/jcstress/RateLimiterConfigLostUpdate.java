package hunt;

import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.II_Result;

import java.time.Duration;

/**
 * AtomicRateLimiter with limitForPeriod = 2 and timeoutDuration = 0.
 * One thread calls changeLimitForPeriod(5), another changeTimeoutDuration(7 ns).
 * r1 = limitForPeriod, r2 = timeoutDuration in nanoseconds after both calls have returned.
 * Any outcome other than (5, 7) means that one of the two completed configuration changes was lost.
 */
@JCStressTest
@Outcome(id = "5, 7", expect = Expect.ACCEPTABLE, desc = "both changes are in effect")
@Outcome(id = "5, 0", expect = Expect.ACCEPTABLE_INTERESTING, desc = "changeTimeoutDuration was lost")
@Outcome(id = "2, 7", expect = Expect.ACCEPTABLE_INTERESTING, desc = "changeLimitForPeriod was lost")
@State
public class RateLimiterConfigLostUpdate {
    private final AtomicRateLimiter limiter = new AtomicRateLimiter("test",
        RateLimiterConfig.custom()
            .limitForPeriod(2)
            .limitRefreshPeriod(Duration.ofSeconds(1))
            .timeoutDuration(Duration.ZERO)
            .build());

    @Actor
    public void changeLimit() { limiter.changeLimitForPeriod(5); }

    @Actor
    public void changeTimeout() { limiter.changeTimeoutDuration(Duration.ofNanos(7)); }

    @Arbiter
    public void observe(II_Result r) {
        RateLimiterConfig config = limiter.getRateLimiterConfig();
        r.r1 = config.getLimitForPeriod();
        r.r2 = (int) config.getTimeoutDuration().toNanos();
    }
}
