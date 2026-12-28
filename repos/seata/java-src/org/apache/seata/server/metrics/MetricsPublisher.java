/*
 * HUNT STUB, not upstream code. The real org.apache.seata.server.metrics.MetricsPublisher (server module,
 * commit b33d3e1053d5b9afb20be121993e836677d347d5) posts metrics events to the server's EventBus and pulls in
 * GlobalSession, EventBusManager and the rest of the server. RateLimiterHandler.handle calls
 * postRateLimitEvent only when a request is rejected; the hunt tests give the bucket enough tokens that no
 * request is rejected, so this method is never reached.
 */
package org.apache.seata.server.metrics;

import org.apache.seata.server.limit.ratelimit.RateLimitInfo;

public class MetricsPublisher {
    public static void postRateLimitEvent(RateLimitInfo rateLimitInfo) {}
}
