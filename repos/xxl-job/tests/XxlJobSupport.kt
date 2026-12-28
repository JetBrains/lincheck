// xuxueli/xxl-job @ 693d276 (xxl-job-admin, compiled unmodified from java-src/; xxl-job-core 3.5.0 from Maven Central)
// — access to the private members the tests need, the ring thread's beat, and warm-ups run outside Lincheck.
import com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLFU
import com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLRU
import com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper
import com.xxl.tool.core.CollectionTool
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.lang.invoke.VarHandle
import java.util.concurrent.ConcurrentMap

private val SCHEDULE_LOOKUP: MethodHandles.Lookup =
    MethodHandles.privateLookupIn(JobScheduleHelper::class.java, MethodHandles.lookup())

/**
 * The private `pushTimeRing(int ringSecond, int jobId)` (JobScheduleHelper.java:302-311), which the schedule thread
 * calls for every job it pre-reads (lines 119 and 134).
 */
val PUSH_TIME_RING: MethodHandle = SCHEDULE_LOOKUP.findVirtual(
    JobScheduleHelper::class.java, "pushTimeRing",
    MethodType.methodType(Void.TYPE, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
)

/** The private final field `ringData` (line 40): ring second -> job ids. */
val RING_DATA: VarHandle = SCHEDULE_LOOKUP.findVarHandle(JobScheduleHelper::class.java, "ringData", Map::class.java)

/** The ring second every test job fires in. */
const val RING_SECOND = 10

@Suppress("UNCHECKED_CAST")
fun ringDataOf(helper: JobScheduleHelper): MutableMap<Int, MutableList<Int>> =
    RING_DATA.get(helper) as MutableMap<Int, MutableList<Int>>

/**
 * One beat of the ring thread at second [nowSecond]: JobScheduleHelper.java:214-231, with the `catch` of line 245.
 * Copied statement by statement (only the log call of line 226 is left out) because it runs only inside the anonymous
 * `Runnable` that `start()` hands to a real thread with wall-clock sleeps (lines 199-253). It takes the job lists of
 * the current second and of the two before it out of the ring; the jobs it returns are the ones it triggers
 * (line 240). When anything throws, the ring thread logs the error and triggers nothing (lines 245-249): the beat
 * returns `error: <exception>`.
 */
fun ringBeat(ringData: MutableMap<Int, MutableList<Int>>, nowSecond: Int): String {
    try {
        val ringItemData = ArrayList<Int>()
        for (i in 0..2) {
            val ringItemList = ringData.remove((nowSecond + 60 - i) % 60)
            if (CollectionTool.isNotEmpty(ringItemList)) {
                val ringItemListDistinct = ringItemList!!.stream().distinct().toList()
                if (ringItemListDistinct.size < ringItemList.size) {
                    // line 226 logs a warning
                }
                ringItemData.addAll(ringItemListDistinct)
            }
        }
        return ringItemData.toString()
    } catch (e: Throwable) {
        return "error: " + e.javaClass.simpleName
    }
}

private val LRU_LOOKUP: MethodHandles.Lookup =
    MethodHandles.privateLookupIn(ExecutorRouteLRU::class.java, MethodHandles.lookup())
private val LFU_LOOKUP: MethodHandles.Lookup =
    MethodHandles.privateLookupIn(ExecutorRouteLFU::class.java, MethodHandles.lookup())

/** `ExecutorRouteLRU.jobLRUMap` (ExecutorRouteLRU.java:28) and `CACHE_VALID_TIME` (line 29), both static. */
private val LRU_MAP: VarHandle = LRU_LOOKUP.findStaticVarHandle(ExecutorRouteLRU::class.java, "jobLRUMap", ConcurrentMap::class.java)
private val LRU_VALID: VarHandle = LRU_LOOKUP.findStaticVarHandle(ExecutorRouteLRU::class.java, "CACHE_VALID_TIME", Long::class.javaPrimitiveType!!)

/** `ExecutorRouteLFU.jobLfuMap` (ExecutorRouteLFU.java:26) and `CACHE_VALID_TIME` (line 27), both static. */
private val LFU_MAP: VarHandle = LFU_LOOKUP.findStaticVarHandle(ExecutorRouteLFU::class.java, "jobLfuMap", ConcurrentMap::class.java)
private val LFU_VALID: VarHandle = LFU_LOOKUP.findStaticVarHandle(ExecutorRouteLFU::class.java, "CACHE_VALID_TIME", Long::class.javaPrimitiveType!!)

/** The constant that Lincheck returns for `System.currentTimeMillis()` inside the operations. */
private const val LINCHECK_NOW = 1337L

/**
 * Puts the router's static state where its daily clear (ExecutorRouteLRU.java:34-37, ExecutorRouteLFU.java:32-35)
 * leaves it at Lincheck's clock:
 * an empty job map and a cache valid for one more day. The routers keep their state in static fields, so every test
 * instance starts from this state instead of the previous invocation's leftovers.
 */
fun resetLruRouter() {
    (LRU_MAP.get() as ConcurrentMap<*, *>).clear()
    LRU_VALID.set(LINCHECK_NOW + 1000L * 60 * 60 * 24)
}

/** The same for the LFU router. */
fun resetLfuRouter() {
    (LFU_MAP.get() as ConcurrentMap<*, *>).clear()
    LFU_VALID.set(LINCHECK_NOW + 1000L * 60 * 60 * 24)
}

/** The job whose trigger is routed; one job, as two triggers of the same job are. */
const val JOB_ID = 2

/** `ok` when [address] is one of [addresses]; the route result otherwise. */
fun routeOutcome(address: String?, addresses: List<String>): String =
    if (address != null && addresses.contains(address)) "ok" else "bad: $address"

/**
 * Runs, outside Lincheck, the code paths the operations use for the first time: the `invokedynamic` string
 * concatenation of `pushTimeRing` (line 310), the method handle adaptation, the stream classes of the beat, and the
 * routers' class initialisation. Called from `options()` of every test.
 */
fun warmUp() {
    val helper = JobScheduleHelper()
    PUSH_TIME_RING.invoke(helper, 0, 0)
    PUSH_TIME_RING.invoke(helper, 0, 0)
    ringBeat(ringDataOf(helper), 0)
    val two: List<String> = java.util.List.of("e1", "e2")
    ExecutorRouteLRU().route(99, two)
    ExecutorRouteLRU().route(99, two)
    ExecutorRouteLFU().route(99, java.util.List.of("e1"))
    ExecutorRouteLFU().route(99, java.util.List.of("e1"))
    resetLruRouter()
    resetLfuRouter()
}
