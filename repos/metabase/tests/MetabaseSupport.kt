// metabase/metabase @94ab3cde — shared support of the tests: loads the Clojure code under test and exposes it.
//
// Metabase publishes no JVM artifact. The namespaces are AOT-compiled by MetabaseAot.aot from unmodified copies of
// the upstream files under tests/resources/metabase-src (see tests/resources/hunt/metabase_forms.clj).
// Everything is loaded, and every operation of the tests is run once, on the JUnit thread before the model checker
// starts: loading runs the namespaces' top-level forms and fills the protocol caches, which would otherwise be
// written for the first time inside the analysed code.
import clojure.java.api.Clojure
import clojure.lang.AFn
import clojure.lang.Atom
import clojure.lang.IDeref
import clojure.lang.IFn
import clojure.lang.IPersistentMap
import clojure.lang.Keyword
import clojure.lang.PersistentArrayMap
import clojure.lang.PersistentHashSet
import clojure.lang.PersistentVector
import clojure.lang.Var
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

object Metabase {
    private fun v(ns: String, name: String): Var = Clojure.`var`(ns, name) as Var
    private fun fn(ns: String, name: String): IFn = v(ns, name).deref() as IFn
    private fun kw(ns: String, name: String): Keyword = Keyword.intern(ns, name)
    private fun map(vararg kvs: Any?): IPersistentMap = PersistentArrayMap(arrayOf(*kvs))

    private val isa: IFn

    // ---- metabase.types.coercion-hierarchies (src/metabase/types/coercion_hierarchies.cljc) ----

    private const val CH = "metabase.types.coercion-hierarchies"
    private val defineTypes: IFn
    private val baseTypeHierarchy: IFn
    private val effectiveTypeHierarchy: IFn
    private val strategyToAllowedBaseTypes: Atom
    private val strategyToEffectiveType: Atom
    private val baseTypeHierarchyCache: Atom
    private val effectiveTypeHierarchyCache: Atom

    /** Base type, effective type and two coercion strategies that exist only in the tests. */
    val HUNT_TEXT: Keyword = kw("type", "HuntText")
    val HUNT_DATE: Keyword = kw("type", "HuntDate")
    val STRATEGY_X: Keyword = kw("Coercion", "HuntX->Date")
    val STRATEGY_Y: Keyword = kw("Coercion", "HuntY->Date")

    /** The coercion state of a freshly loaded namespace: no strategies, both hierarchy caches empty (nil). */
    fun resetCoercionState() {
        strategyToAllowedBaseTypes.reset(PersistentArrayMap.EMPTY)
        strategyToEffectiveType.reset(PersistentArrayMap.EMPTY)
        baseTypeHierarchyCache.reset(null)
        effectiveTypeHierarchyCache.reset(null)
    }

    /** `(define-types! strategy :type/HuntText :type/HuntDate)`, as `metabase.types.core` does at load time. */
    fun defineTypes(strategy: Keyword) {
        defineTypes.invoke(strategy, HUNT_TEXT, HUNT_DATE)
    }

    /** `(isa? (base-type-hierarchy) :type/HuntText strategy)`: what `types/is-coercible-from?` asks (core.cljc:509). */
    fun coercibleFrom(strategy: Keyword): Boolean =
        isa.invoke(baseTypeHierarchy.invoke(), HUNT_TEXT, strategy) as Boolean

    /** `(isa? (effective-type-hierarchy) strategy :type/HuntDate)`: what `types/is-coercible-to?` asks (core.cljc:517). */
    fun coercibleTo(strategy: Keyword): Boolean =
        isa.invoke(effectiveTypeHierarchy.invoke(), strategy, HUNT_DATE) as Boolean

    // ---- metabase.util.log.throttle (src/metabase/util/log/throttle.cljc) ----

    private val allow: IFn
    private val throttleState: Atom
    val KEY_A: Keyword = kw("hunt", "a")
    val KEY_B: Keyword = kw("hunt", "b")
    const val HOUR_MS = 3_600_000L

    /** The throttle registry of a freshly loaded namespace: `(atom {})` (throttle.cljc:7-10). */
    fun resetThrottleState() {
        throttleState.reset(PersistentArrayMap.EMPTY)
    }

    /** `(allow? k 3600000)`: true for the one caller per hour and key that is let through. */
    fun allowHourly(k: Keyword): Boolean = allow.invoke(k, HOUR_MS) as Boolean

    // ---- metabase.global-system.system (src/metabase/global_system/system.clj:25-294) ----

    private const val GS = "metabase.global-system.system"
    private val mutableComponentHandle: IFn
    private val ensureStarted: IFn
    private val stop: IFn
    private val mcReset: IFn
    private val roots: Atom
    private val rootLocks: ConcurrentHashMap<*, *>
    private val startedComponents: Atom
    private val startOrder: Atom
    private val stopping: Atom
    private val admissions: Atom
    val COMPONENT: Keyword = kw("hunt", "component")

    /**
     * The global-system registries of a freshly loaded namespace (system.clj:27-30, 60-63, 149-172), then a handle
     * whose root is installed as nil, as `mutable-component-handle` with an `init-root` does (system.clj:133-144).
     */
    fun resetGlobalSystem(): IDeref {
        roots.reset(PersistentArrayMap.EMPTY)
        rootLocks.clear()
        startedComponents.reset(PersistentArrayMap.EMPTY)
        startOrder.reset(PersistentVector.EMPTY)
        stopping.reset(PersistentHashSet.EMPTY)
        admissions.reset(map(Keyword.intern("halted?"), false, Keyword.intern("starting"), PersistentArrayMap.EMPTY))
        return mutableComponentHandle.invoke(COMPONENT, InitNil) as IDeref
    }

    /** `init-root` that installs nil. */
    object InitNil : AFn() {
        override fun invoke(): Any? = null
    }

    /** Component start function: returns the number of times it has run for this test instance. */
    class CountingStart : AFn() {
        private var starts = 0L
        override fun invoke(): Any = ++starts
    }

    /** Component stop function. */
    object NoopStop : AFn() {
        override fun invoke(value: Any?): Any? = null
    }

    /** `(ensure-started! handle start stop)`; an ex-info becomes its message, so that results stay comparable. */
    fun ensureStarted(handle: IDeref, start: IFn): Any? =
        try {
            ensureStarted.invoke(handle, start, NoopStop)
        } catch (e: clojure.lang.ExceptionInfo) {
            "ex-info: ${e.message}"
        }

    /** `(stop! handle)`: true if a running component was stopped. */
    fun stop(handle: IDeref): Boolean = stop.invoke(handle) as Boolean

    /** `(mc/reset! handle value)`: writes the root under the slot lock and returns the value. */
    fun reset(handle: IDeref, value: Long): Any? = mcReset.invoke(handle, value)

    // ---- metabase.notification.send (src/metabase/notification/send.clj:316-455) ----

    private const val NS = "metabase.notification.send"
    private val createDedupPriorityQueue: IFn
    private val putNotification: IFn
    private val takeNotificationWithTimeout: IFn
    private val queueSize: IFn
    private val ID: Keyword = Keyword.intern("id")
    private val VERSION: Keyword = Keyword.intern("version")

    /** A fresh `DedupPriorityQueue` from the namespace's own constructor (send.clj:442-455). */
    fun newNotificationQueue(): Any = createDedupPriorityQueue.invoke()

    /**
     * `(put-notification! queue {:id id, :version version})`. No `:triggering_subscription`, so the deadline is
     * `(t/plus (t/local-date-time) (t/seconds 30))` (send.clj:353-373). Returns the `:version` of the replaced
     * notification, or null.
     */
    fun put(queue: Any, id: Int, version: Int): Long? {
        val replaced = putNotification.invoke(queue, map(ID, id.toLong(), VERSION, version.toLong())) as IPersistentMap?
        return replaced?.valAt(VERSION) as Long?
    }

    /** `(take-notification-with-timeout! queue 0)`: the next notification as "id/version", or null when empty. */
    fun take(queue: Any): String? {
        val n = takeNotificationWithTimeout.invoke(queue, 0L) as IPersistentMap? ?: return null
        return "${n.valAt(ID)}/${n.valAt(VERSION)}"
    }

    /** `(queue-size queue)`. */
    fun size(queue: Any): Int = (queueSize.invoke(queue) as Number).toInt()

    init {
        val start = System.nanoTime()
        val require = Clojure.`var`("clojure.core", "require")
        for (ns in listOf(CH, "metabase.util.log.throttle", "metabase.global-system.mutable-component", GS, NS)) {
            require.invoke(Clojure.read(ns))
        }
        isa = fn("clojure.core", "isa?")

        defineTypes = fn(CH, "define-types!")
        baseTypeHierarchy = fn(CH, "base-type-hierarchy")
        effectiveTypeHierarchy = fn(CH, "effective-type-hierarchy")
        strategyToAllowedBaseTypes = v(CH, "strategy->allowed-base-types").deref() as Atom
        strategyToEffectiveType = v(CH, "strategy->effective-type").deref() as Atom
        baseTypeHierarchyCache = v(CH, "base-type-hierarchy*").deref() as Atom
        effectiveTypeHierarchyCache = v(CH, "effective-type-hierarchy*").deref() as Atom

        allow = fn("metabase.util.log.throttle", "allow?")
        throttleState = v("metabase.util.log.throttle", "state").deref() as Atom

        mutableComponentHandle = fn(GS, "mutable-component-handle")
        ensureStarted = fn(GS, "ensure-started!")
        stop = fn(GS, "stop!")
        mcReset = fn("metabase.global-system.mutable-component", "reset!")
        roots = v(GS, "roots").deref() as Atom
        rootLocks = v(GS, "root-locks").deref() as ConcurrentHashMap<*, *>
        startedComponents = v(GS, "started-components").deref() as Atom
        startOrder = v(GS, "start-order").deref() as Atom
        stopping = v(GS, "stopping").deref() as Atom
        admissions = v(GS, "admissions").deref() as Atom

        createDedupPriorityQueue = fn(NS, "create-dedup-priority-queue")
        putNotification = fn(NS, "put-notification!")
        takeNotificationWithTimeout = fn(NS, "take-notification-with-timeout!")
        queueSize = fn(NS, "queue-size")

        // The deadline of a notification is read from java-time's clock: keep it constant (GUIDE.md §3, rule 4), so
        // that the order of the queue does not depend on when an operation happens to run.
        v("java-time.clock", "*clock*").bindRoot(Clock.fixed(Instant.parse("2026-12-12T00:00:00Z"), ZoneOffset.UTC))

        // The code under test must come from the AOT classes, not from the run-time compiler.
        val app = ClassLoader.getSystemClassLoader()
        for (f in listOf(defineTypes, baseTypeHierarchy, allow, mutableComponentHandle, ensureStarted, stop, mcReset,
                         createDedupPriorityQueue, putNotification)) {
            check(f.javaClass.classLoader === app) { "${f.javaClass.name} is not AOT-compiled: run MetabaseAot.aot" }
        }

        // Every operation once.
        resetCoercionState()
        check(!coercibleFrom(STRATEGY_X) && !coercibleTo(STRATEGY_X))
        defineTypes(STRATEGY_X)
        check(coercibleFrom(STRATEGY_X) && coercibleTo(STRATEGY_X) && !coercibleFrom(STRATEGY_Y))
        defineTypes(STRATEGY_Y)
        check(coercibleFrom(STRATEGY_Y) && coercibleTo(STRATEGY_Y))
        resetCoercionState()
        check(!coercibleFrom(STRATEGY_X))

        resetThrottleState()
        check(allowHourly(KEY_A) && !allowHourly(KEY_A) && allowHourly(KEY_B))
        resetThrottleState()

        val h = resetGlobalSystem()
        check(h.deref() == null)
        val starter = CountingStart()
        check(ensureStarted(h, starter) == 1L && ensureStarted(h, starter) == 1L && h.deref() == 1L)
        check(reset(h, 7L) == 7L && h.deref() == 7L)
        check(stop(h) && !stop(h) && h.deref() == null)
        check(ensureStarted(h, starter) == 2L)
        resetGlobalSystem()

        val q = newNotificationQueue()
        check(take(q) == null && put(q, 2, 1) == null && put(q, 3, 1) == null && put(q, 2, 2) == 1L && size(q) == 2)
        check(take(q) == "2/2" && take(q) == "3/1" && take(q) == null && size(q) == 0)

        println("METABASE_WARMUP millis=${(System.nanoTime() - start) / 1_000_000} " +
            "queue=${q.javaClass.name} handle=${h.javaClass.name}")
    }

    fun touch() {}
}
