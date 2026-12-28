// logseq/logseq @004026859c — shared support of the tests: loads the macro namespace under test from its AOT classes
// (LogseqAot) and calls the macro function the way the ClojureScript analyser expands a `(defkeywords ...)` form.
//
// logseq.common.defkeywords (deps/common/src/logseq/common/defkeywords.cljc) is the only JVM code of the repository
// with shared mutable state that several threads reach: its macro runs inside the shadow-cljs compiler, which compiles
// independent namespaces in parallel on an executor by default (shadow-cljs 3.4.6 compiler.clj:1263-1327, 1369-1383), and
// all the expansions of one compiler JVM share the global `*defined-kws` registry, a `(volatile! {})` (line 5).
//
// Everything is loaded, and every operation is run once, on the JUnit thread before the model checker starts.
import clojure.java.api.Clojure
import clojure.lang.Atom
import clojure.lang.ExceptionInfo
import clojure.lang.IFn
import clojure.lang.IObj
import clojure.lang.Keyword
import clojure.lang.PersistentArrayMap
import clojure.lang.PersistentList
import clojure.lang.Symbol
import clojure.lang.Util
import clojure.lang.Var
import clojure.lang.Volatile

/** One implementation of the `defkeywords` macro: the upstream namespace, or the test-only fixed copy. */
class DefkeywordsImpl(ns: String) {
    private val macro: IFn
    private val registry: Any

    init {
        Clojure.`var`("clojure.core", "require").invoke(Clojure.read(ns))
        val v = Clojure.`var`(ns, "defkeywords") as Var
        check(v.isMacro) { "$ns/defkeywords is not a macro" }
        macro = v.deref() as IFn
        registry = (Clojure.`var`(ns, "*defined-kws") as Var).deref()
        check(macro.javaClass.classLoader === ClassLoader.getSystemClassLoader()) {
            "${macro.javaClass.name} is not AOT-compiled: run LogseqAot.aot"
        }
    }

    /** The registry of a freshly loaded namespace, `{}` (defkeywords.cljc:5), or [content]. */
    fun reset(content: Any = PersistentArrayMap.EMPTY) {
        when (registry) {
            is Volatile -> registry.reset(content)
            is Atom -> registry.reset(content)
            else -> error("unexpected registry ${registry.javaClass}")
        }
    }

    /**
     * Expands `(defkeywords :hunt/kw<kw> {:doc "hunt"})` read from source file number [file]:
     * "ok", or "duplicate" when the macro throws "keyword already defined somewhere else" (defkeywords.cljc:25).
     */
    fun define(file: Int, kw: Int): String =
        try {
            macro.invoke(Logseq.form(file, kw), null, Logseq.keyword(kw), Logseq.CONFIG)
            "ok"
        } catch (e: ExceptionInfo) {
            "duplicate"
        }

    /** The registry map. */
    fun content(): Any? = when (registry) { is Volatile -> registry.deref(); is Atom -> registry.deref(); else -> null }

    /** Names of the keywords in the registry, sorted. */
    fun registered(): String = (content() as Map<*, *>).keys.map { (it as Keyword).name }.sorted().joinToString(",")
}

object Logseq {
    /** Source files of the forms, by number: three namespaces of the db-worker and app builds that use the macro. */
    private val FILES = arrayOf("", "frontend/worker/undo_redo.cljs", "frontend/worker/sync/const.cljs",
                                "frontend/common_keywords.cljs")
    private val KEYWORDS = arrayOf<Keyword?>(null, Keyword.intern("hunt", "kw1"), Keyword.intern("hunt", "kw2"),
                                              Keyword.intern("hunt", "kw3"))
    val CONFIG: Any = PersistentArrayMap(arrayOf<Any?>(Keyword.intern("doc"), "hunt"))
    private val FORMS: Array<Array<Any?>>

    fun keyword(kw: Int): Keyword = KEYWORDS[kw]!!
    fun form(file: Int, kw: Int): Any = FORMS[file][kw]!!

    /**
     * The registry after `(defkeywords :hunt/kw3 {...})` in frontend/common_keywords.cljs, built before the run.
     * The finding tests start from it: a registry that already holds an unrelated keyword. Being created outside the
     * run, its entry array is shared for the classic checker, whose lookups in it are then switch points
     * (see ToolGapClassicEmptyRegistryTest).
     */
    val REGISTRY_KW3: Any

    val ORIGINAL: DefkeywordsImpl
    val FIXED: DefkeywordsImpl

    init {
        val start = System.nanoTime()
        val sym = Symbol.intern("defkeywords")
        FORMS = Array(FILES.size) { f ->
            Array(KEYWORDS.size) { k ->
                if (f == 0 || k == 0) null
                else (PersistentList.create(listOf(sym, KEYWORDS[k], CONFIG)) as IObj).withMeta(
                    PersistentArrayMap(arrayOf<Any?>(Keyword.intern("file"), FILES[f], Keyword.intern("line"), 7L,
                                                     Keyword.intern("column"), 1L)))
            }
        }
        REGISTRY_KW3 = PersistentArrayMap(arrayOf<Any?>(KEYWORDS[3], (FORMS[3][3] as IObj).meta()))
        ORIGINAL = DefkeywordsImpl("logseq.common.defkeywords")
        FIXED = DefkeywordsImpl("hunt.defkeywords-fixed")
        // Every operation once, including the throwing path; both implementations agree sequentially.
        for (impl in listOf(ORIGINAL, FIXED)) {
            impl.reset()
            check(impl.define(1, 1) == "ok" && impl.define(1, 1) == "ok" && impl.define(2, 2) == "ok")
            check(impl.define(2, 1) == "duplicate" && impl.define(2, 1) == "ok" && impl.define(1, 1) == "duplicate")
            check(impl.registered() == "kw1,kw2") { impl.registered() }
            impl.reset()
            check(impl.registered() == "")
            check(impl.define(3, 3) == "ok" && Util.equiv(impl.content(), REGISTRY_KW3)) { "${impl.content()}" }
            impl.reset(REGISTRY_KW3)
            check(impl.define(1, 1) == "ok" && impl.define(2, 1) == "duplicate" && impl.registered() == "kw1,kw3")
            impl.reset()
        }
        println("LOGSEQ_WARMUP millis=${(System.nanoTime() - start) / 1_000_000}")
    }

    fun touch() {}
}
