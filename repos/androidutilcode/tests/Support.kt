// AndroidUtilCode @7b4caf9e — helpers shared by the tests: a direct deliver executor and a recording
// ThreadUtils.Task, a bus receiver, and reflective access to a fresh (non-singleton) BusUtils instance.
import com.blankj.utilcode.util.BusUtils
import com.blankj.utilcode.util.ThreadUtils
import java.lang.reflect.Method
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the task's callbacks at once on the calling thread. `Task.setDeliver` (ThreadUtils.java:1303) replaces the
 * default deliver, which posts the callbacks to Android's main thread (lines 1380-1390); with this one, onSuccess and
 * onFail run inside `run()` and onCancel runs inside `cancel()`.
 */
class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/**
 * A `ThreadUtils.Task` whose `doInBackground` returns 1 (or throws, if [fail]) and whose callbacks only count.
 *
 * `onDone()` is overridden without calling `super.onDone()`: the library's version (ThreadUtils.java:1329-1336) only
 * removes the task from the static `TASK_POOL_MAP` (the tests run the task directly, so it was never put there) and
 * cancels the timeout timer (none is set). Calling it would initialise the outer class `ThreadUtils`, whose static
 * initializer needs Android's main `Looper` and starts a `java.util.Timer` thread (lines 39-46).
 */
class RecordingTask(private val fail: Boolean) : ThreadUtils.Task<Int>() {
    private val success = AtomicInteger()
    private val cancel = AtomicInteger()
    private val failed = AtomicInteger()
    private val done = AtomicInteger()

    override fun doInBackground(): Int {
        if (fail) throw IllegalStateException("doInBackground failed")
        return 1
    }

    override fun onSuccess(result: Int?) { success.incrementAndGet() }
    override fun onCancel() { cancel.incrementAndGet() }
    override fun onFail(t: Throwable?) { failed.incrementAndGet() }
    override fun onDone() { done.incrementAndGet() }

    fun outcome(): String =
        "onSuccess=${success.get()} onFail=${failed.get()} onCancel=${cancel.get()} onDone=${done.get()}"
}

/** A bus object; the tests register `onEvent()` for one tag, as the bus plugin does for a `@BusUtils.Bus` method. */
class BusReceiver {
    val calls = AtomicInteger()
    fun onEvent() { calls.incrementAndGet() }
}

/** "a,b", "a", "b" or "": which receivers were called since their counts were [a0] and [b0]. */
fun reachedSince(a: BusReceiver, a0: Int, b: BusReceiver, b0: Int): String {
    val gotA = a.calls.get() != a0
    val gotB = b.calls.get() != b0
    return if (gotA && gotB) "a,b" else if (gotA) "a" else if (gotB) "b" else ""
}

/**
 * Reflective access to `BusUtils`. Its public API is static and works on one lazily created singleton
 * (BusUtils.java:104-106, 456-458), whose state would leak from one Lincheck invocation into the next; the tests build
 * a fresh instance per invocation through the private constructor and call the private methods that the static
 * methods delegate to (`register` -> `registerInner`, `unregister` -> `unregisterInner`, `post` -> `postInner`, lines 67-81).
 */
object BusReflect {
    private val cls = BusUtils::class.java
    private val ctor = cls.getDeclaredConstructor().apply { isAccessible = true }
    private val registerBus: Method = cls.getDeclaredMethod(
        "registerBus", String::class.java, String::class.java, String::class.java, String::class.java,
        String::class.java, Boolean::class.javaPrimitiveType, String::class.java, Int::class.javaPrimitiveType,
    ).apply { isAccessible = true }
    private val registerInner: Method = cls.getDeclaredMethod("registerInner", Any::class.java).apply { isAccessible = true }
    private val unregisterInner: Method =
        cls.getDeclaredMethod("unregisterInner", Any::class.java).apply { isAccessible = true }
    private val postInner: Method =
        cls.getDeclaredMethod("postInner", String::class.java, Any::class.java).apply { isAccessible = true }
    /** The marker `BusUtils.post(tag)` passes for "no argument" (line 32, 76). */
    private val noArg: Any = cls.getDeclaredField("NULL").apply { isAccessible = true }.get(null)

    /**
     * A fresh BusUtils with one non-sticky POSTING bus: `BusReceiver.onEvent()` under [tag], registered the way the
     * plugin-injected `init()` does (`registerBus`, lines 50-65). One `post` before any `register` resolves the
     * `Method` (lines 228-234), so that the tested operations do not look it up.
     */
    fun newBus(tag: String): Any {
        val bus = ctor.newInstance()
        registerBus.invoke(bus, tag, BusReceiver::class.java.name, "onEvent", "", "", false, "POSTING", 0)
        post(bus, tag)
        return bus
    }

    fun register(bus: Any, receiver: Any) { registerInner.invoke(bus, receiver) }
    fun unregister(bus: Any, receiver: Any) { unregisterInner.invoke(bus, receiver) }
    fun post(bus: Any, tag: String) { postInner.invoke(bus, tag, noArg) }
}
