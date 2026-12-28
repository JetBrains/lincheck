// penpot/penpot @31c139b4 — shared support of the tests: loads the Clojure code under test and exposes it.
//
// Penpot publishes no JVM artifact. The namespaces come from unmodified copies of the upstream files under
// tests/resources (copied to the classpath by hunt-compile; app.common.UUIDv8 comes from java-src), compiled
// ahead of time into out/classes by PenpotAot.aot (see hunt/penpot_forms.clj for why and for app.jobs).
// Everything is loaded, and every operation of the tests is run once, on the JUnit thread before the model
// checker starts: this fills the protocol and keyword call-site caches, which would otherwise be written for
// the first time inside the analysed code.
import clojure.java.api.Clojure
import clojure.lang.AFn
import clojure.lang.Atom
import clojure.lang.IFn
import clojure.lang.IHashEq
import clojure.lang.IPersistentMap
import clojure.lang.Keyword
import clojure.lang.PersistentArrayMap
import clojure.lang.Var
import java.time.Instant
import java.util.UUID

object Penpot {
    private fun fn(ns: String, name: String): IFn = (Clojure.`var`(ns, name) as Var).deref() as IFn

    // ---- app.jobs (backend/src/app/jobs.clj:822-872, compiled by hunt.penpot-forms/aot!) ----

    /** `app.jobs/should-write?` — `[state-ref job-id now interval]`, the throttle gate of `heartbeat`. */
    val shouldWrite: IFn

    /** `app.jobs/heartbeat-interval`: `(ct/duration {:seconds 1})`, what `heartbeat` passes for `heartbeats`. */
    val heartbeatInterval: Any

    val JOB_ID: UUID = UUID(0x0190a1b2c3d48000L, -0x7000000000000007L)
    val NOW: Instant = Instant.ofEpochMilli(1_765_500_000_000L)

    /** `(atom {})`: a fresh throttle registry of the shape of `app.jobs/heartbeats` (jobs.clj:835). */
    fun newThrottleState(): Atom = Atom(PersistentArrayMap.EMPTY)

    /** `(should-write? state JOB_ID NOW heartbeat-interval)`. */
    fun heartbeatGate(state: Atom): Boolean = shouldWrite.invoke(state, JOB_ID, NOW, heartbeatInterval) as Boolean

    // ---- app.common.types.objects-map (common/src/app/common/types/objects_map.cljc) ----

    private val omapCreate: IFn
    val KEY_PRESENT: UUID = UUID(0x0190a1b2c3d48001L, -0x7000000000000001L)
    val KEY_ABSENT: UUID = UUID(0x0190a1b2c3d48002L, -0x7000000000000002L)

    /**
     * `(assoc (omap/create) KEY_PRESENT 42)`: an ObjectsMap with `cache = {KEY_PRESENT 42}`,
     * `data = {KEY_PRESENT nil}`, `modified = true`, `hash = nil` (objects_map.cljc:439-444, 477-489).
     */
    fun newObjectsMap(): IPersistentMap = (omapCreate.invoke() as IPersistentMap).assoc(KEY_PRESENT, 42L)

    // ---- app.util.pointer-map (backend/src/app/util/pointer_map.clj) ----

    private val pmapCreate: IFn

    /** `app.util.pointer-map/loaded?` (the protocol function). */
    val pmapLoaded: IFn

    val KA: Keyword = Keyword.intern("a")
    val KB: Keyword = Keyword.intern("b")
    private val FILE_ID = UUID(0x0190a1b2c3d48003L, -0x7000000000000003L)
    private val POINTER_ID = UUID(0x0190a1b2c3d48004L, -0x7000000000000004L)

    /**
     * `(pmap/create POINTER_ID {:file-id FILE_ID})`: a pointer read back from storage, not loaded yet
     * (pointer_map.clj:255-261), as the fressian read handler builds it (pointer_map.clj:300-307).
     */
    fun newPointer(): IPersistentMap =
        pmapCreate.invoke(POINTER_ID, PersistentArrayMap(arrayOf<Any?>(Keyword.intern("file-id"), FILE_ID))) as IPersistentMap

    /**
     * Stands in for the root value of `*load-fn*` in `app.util.pointer-map`, which the backend binds to
     * `(partial app.features.fdata/load-pointer cfg)`: it returns the stored fragment of the pointer,
     * a freshly built map on every call, as decoding a database row does.
     */
    class FragmentLoader : AFn() {
        override fun invoke(fileId: Any?, id: Any?): Any = PersistentArrayMap(arrayOf<Any?>(KA, 1L, KB, 2L))
    }

    init {
        val start = System.nanoTime()
        val require = Clojure.`var`("clojure.core", "require")
        require.invoke(Clojure.read("app.common.types.objects-map"))
        require.invoke(Clojure.read("app.util.pointer-map"))
        require.invoke(Clojure.read("app.jobs"))
        shouldWrite = fn("app.jobs", "should-write?")
        heartbeatInterval = (Clojure.`var`("app.jobs", "heartbeat-interval") as Var).deref()
        omapCreate = fn("app.common.types.objects-map", "create")
        pmapCreate = fn("app.util.pointer-map", "create")
        pmapLoaded = fn("app.util.pointer-map", "loaded?")
        val loadFnVar = Clojure.`var`("app.util.pointer-map", "*load-fn*") as Var
        loadFnVar.bindRoot(FragmentLoader())

        // The code under test must come from the AOT classes, not from the run-time compiler.
        val app = ClassLoader.getSystemClassLoader()
        for (f in listOf(shouldWrite, omapCreate, pmapCreate, pmapLoaded)) {
            check(f.javaClass.classLoader === app) { "${f.javaClass.name} is not AOT-compiled: run PenpotAot.aot" }
        }
        val shouldWriteLine = (Clojure.`var`("app.jobs", "should-write?") as Var).meta().valAt(Keyword.intern("line"))

        // Every operation once, with the classes the tests use.
        val state = newThrottleState()
        check(heartbeatGate(state) && !heartbeatGate(state)) { "should-write?: expected true, then false" }
        val m = newObjectsMap()
        check(m.valAt(KEY_PRESENT) == 42L && m.valAt(KEY_ABSENT) == null && m.count() == 1)
        check(!m.containsKey(KEY_ABSENT) && m.containsKey(KEY_PRESENT))
        check((m as IHashEq).hasheq() == (m as IHashEq).hasheq())
        val p = newPointer()
        check(pmapLoaded.invoke(p) == false)
        check(p.valAt(KA) == 1L && p.count() == 2 && pmapLoaded.invoke(p) == true)
        val q = newPointer()
        check(q.count() == 2 && q.valAt(KB) == 2L)
        check(m.javaClass.classLoader === app && p.javaClass.classLoader === app) { "deftypes are not AOT-compiled" }
        println("PENPOT_WARMUP millis=${(System.nanoTime() - start) / 1_000_000} should-write?-line=$shouldWriteLine " +
            "objects-map=${m.javaClass.name} pointer-map=${p.javaClass.name}")
    }

    fun touch() {}
}
