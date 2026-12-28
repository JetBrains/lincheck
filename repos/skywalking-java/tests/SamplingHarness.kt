// Test harness for org.apache.skywalking.apm.agent.core.sampling.SamplingService of the SkyWalking Java agent 9.6.0.
//
// SamplingService.boot() needs the agent's ServiceManager singleton (ConfigurationDiscoveryService) and starts a
// ScheduledThreadPoolExecutor. The harness instead gives every instance the two fields boot() would set:
// a SamplingRateWatcher (the class the dynamic configuration notifies) and a manual scheduler that keeps the
// periodic reset task instead of running it. Everything else is the library's unmodified code.
import org.apache.skywalking.apm.agent.core.conf.dynamic.AgentConfigChangeWatcher
import org.apache.skywalking.apm.agent.core.conf.dynamic.watcher.SamplingRateWatcher
import org.apache.skywalking.apm.agent.core.logging.api.LogManager
import org.apache.skywalking.apm.agent.core.sampling.SamplingService
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

private val UNSAFE: sun.misc.Unsafe =
    sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }

private val WATCHER_OFFSET = UNSAFE.objectFieldOffset(SamplingService::class.java.getDeclaredField("samplingRateWatcher"))
private val SCHEDULER_OFFSET = UNSAFE.objectFieldOffset(SamplingService::class.java.getDeclaredField("service"))

/** Keeps the periodic task that SamplingService schedules; [tick] runs it once, as the 3-second timer would. */
class ManualScheduler : AbstractExecutorService(), ScheduledExecutorService {
    @JvmField var periodic: Runnable? = null

    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> {
        periodic = command
        return ManualFuture()
    }

    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
        throw UnsupportedOperationException()
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> = throw UnsupportedOperationException()
    override fun <V> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V> = throw UnsupportedOperationException()
    override fun execute(command: Runnable) = throw UnsupportedOperationException()
    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
    override fun isShutdown() = false
    override fun isTerminated() = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true

    fun tick() { periodic?.run() }
}

class ManualFuture : ScheduledFuture<Any?> {
    @JvmField var cancelled = false
    override fun getDelay(unit: TimeUnit) = 0L
    override fun compareTo(other: Delayed) = 0
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean { cancelled = true; return true }
    override fun isCancelled() = cancelled
    override fun isDone() = cancelled
    override fun get(): Any? = null
    override fun get(timeout: Long, unit: TimeUnit): Any? = null
}

/** A SamplingService in the state boot() leaves it in with the default configuration (sampling off). */
class Sampler {
    companion object {
        // Runs before SamplingService and SamplingRateWatcher are initialised: their static loggers become NoopLogger
        // instead of the PatternLogger, which would format dates and thread names and print them inside the scenario.
        init { LogManager.setLogResolver(null) }
    }

    val service = SamplingService()
    private val watcher = SamplingRateWatcher("agent.sample_n_per_3_secs", service)
    val scheduler = ManualScheduler()

    init {
        UNSAFE.putObject(service, WATCHER_OFFSET, watcher)
        UNSAFE.putObject(service, SCHEDULER_OFFSET, scheduler)
    }

    /** What ConfigurationDiscoveryService does when the backend sends a new agent.sample_n_per_3_secs. */
    fun setRate(n: Int) =
        watcher.notify(AgentConfigChangeWatcher.ConfigChangeEvent(n.toString(), AgentConfigChangeWatcher.EventType.MODIFY))
}
