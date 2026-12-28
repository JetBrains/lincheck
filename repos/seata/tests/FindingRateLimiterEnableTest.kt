// Seata server (github:apache/incubator-seata@b33d3e1, same code as the 2.6.0 release) —
// org.apache.seata.server.limit.ratelimit.RateLimiterHandler + TokenBucketLimiter:
// switching the rate limiter on at run time while a GlobalBegin request is handled.
//
// The server builds the limiter with the no-arg constructor and init() (EnhancedServiceLoader.java:726-731).
// With the default `server.ratelimit.enable = false` (DefaultValues.java:618), init() never builds the bucket
// (TokenBucketLimiter.java:94), so `bucket` stays null. A configuration change of `server.ratelimit.enable` to
// true reaches RateLimiterHandler.onChangeEvent (RateLimiterHandler.java:106-122), which calls
// TokenBucketLimiter.reInit: `this.enable = true` (line 111) first, the new bucket only later (initBucket, line 150).
// Every TC request goes through RateLimiterHandler.handle (DefaultCoordinator.onRequest -> LimitRequestDecorator):
// `if (!rateLimiter.isEnable())` (line 74) then `rateLimiter.canPass()` (line 79) = `bucket.tryConsume(1)`
// (TokenBucketLimiter.java:106). Both fields are plain, non-volatile.
//
// The test uses the no-arg constructor without init() (init() reads the global ConfigurationFactory): the state is
// the one init() leaves with enable=false — enable=false, bucket=null. The handler is built with its public
// constructor; its private one copies the limiter's numbers with obtainConfig(), which the setUp() operation
// replaces by three change events (the limiter is still disabled, so reInit only stores the numbers).
// The bucket gets 100 tokens: no request is ever rejected, so the stubbed MetricsPublisher is never reached.
import org.apache.seata.common.ConfigurationKeys
import org.apache.seata.config.ConfigurationChangeEvent
import org.apache.seata.core.protocol.MessageType
import org.apache.seata.core.protocol.ResultCode
import org.apache.seata.core.protocol.transaction.AbstractTransactionRequestToTC
import org.apache.seata.core.protocol.transaction.AbstractTransactionResponse
import org.apache.seata.core.protocol.transaction.GlobalBeginResponse
import org.apache.seata.core.rpc.RpcContext
import org.apache.seata.server.limit.ratelimit.RateLimiterHandler
import org.apache.seata.server.limit.ratelimit.TokenBucketLimiter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A GlobalBegin request whose TC handler (the coordinator) always succeeds. */
class FakeGlobalBeginRequest : AbstractTransactionRequestToTC() {
    override fun getTypeCode(): Short = MessageType.TYPE_GLOBAL_BEGIN
    override fun handle(rpcContext: RpcContext?): AbstractTransactionResponse {
        val response = GlobalBeginResponse()
        response.resultCode = ResultCode.Success
        return response
    }
}

class FindingRateLimiterEnableTest {
    private var handler: RateLimiterHandler? = null

    @Operation fun setUp() {
        val h = RateLimiterHandler(TokenBucketLimiter())
        h.onChangeEvent(ConfigurationChangeEvent(ConfigurationKeys.RATE_LIMIT_BUCKET_TOKEN_NUM_PER_SECOND, "100"))
        h.onChangeEvent(ConfigurationChangeEvent(ConfigurationKeys.RATE_LIMIT_BUCKET_TOKEN_MAX_NUM, "100"))
        h.onChangeEvent(ConfigurationChangeEvent(ConfigurationKeys.RATE_LIMIT_BUCKET_TOKEN_INITIAL_NUM, "100"))
        handler = h
    }

    /** The configuration center reports `server.ratelimit.enable = true`. */
    @Operation fun enable() = handler!!.onChangeEvent(ConfigurationChangeEvent(ConfigurationKeys.RATE_LIMIT_ENABLE, "true"))

    /** A client's GlobalBegin request reaches the TC. */
    @Operation fun begin(): String = handler!!.handle(FakeGlobalBeginRequest(), null).resultCode.name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(FindingRateLimiterEnableTest::setUp) }
                parallel {
                    thread { actor(FindingRateLimiterEnableTest::enable) }
                    thread { actor(FindingRateLimiterEnableTest::begin) }
                }
                post { actor(FindingRateLimiterEnableTest::begin) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Load the classes (and their slf4j loggers) before the checker starts.
        init { RateLimiterHandler(TokenBucketLimiter()); FakeGlobalBeginRequest() }
    }
}
