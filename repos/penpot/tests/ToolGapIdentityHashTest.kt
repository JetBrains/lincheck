// Tool gap G3 (penpot verifier): inside analysed code an identity-based hashCode() is 0 for every object, so a hash
// table filled before the run misses its own keys during the run.
//
// The model-checking profiles set interceptIdentityHashCodes (TransformationProfile.kt): in analysed code every
// `hashCode()` call goes to Injections.hashCodeDeterministic, which returns identityHashCodeDeterministic(obj) when
// the hash code equals the identity hash code, and that is a stub returning 0 (Injections.java). Outside analysed
// code (class initialisation before the run, the sequential specification) the same object hashes to its real
// identity hash code. No penpot code; under the classic checker:
//   ToolGapPreRunHashMapTest: a java.util.HashMap filled in a static initialiser with a plain Object key whose
//                             bucket is not 0; `get(KEY)` in an operation. Expected "v".
//   ToolGapProtocolCacheTest: Clojure's protocol dispatch (penpot's G3). clojure.core/inst-ms* is called on a Date and
//                             an Instant before the run, which builds its MethodImplCache as a table indexed by the
//                             classes' hash codes (MethodImplCache.findFnFor). The operation calls it on both again
//                             and reports whether the call had to rebuild the cache (-cache-protocol-fn ->
//                             expand-method-impl-cache -> maybe-min-hash). Expected false.
// The @Test method fails when either check fails.
import clojure.java.api.Clojure
import clojure.lang.AFunction
import clojure.lang.IFn
import clojure.lang.Var
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.time.Instant
import java.util.Date

class ToolGapPreRunHashMapTest {
    companion object {
        private fun bucket(h: Int) = (h xor (h ushr 16)) and 15

        /** A key whose bucket in a 16-slot HashMap is not 0 (the bucket of hash code 0). */
        @JvmField val KEY: Any = run {
            var k = Any()
            while (bucket(k.hashCode()) == 0) k = Any()
            k
        }
        @JvmField val TABLE: HashMap<Any, String> = HashMap<Any, String>().also { it[KEY] = "v" }
    }

    @Operation fun get(): String? = TABLE[KEY]
}

class ToolGapProtocolCacheTest {
    companion object {
        @JvmField val INST_MS: Var = Clojure.`var`("clojure.core", "inst-ms*") as Var
        @JvmField val DATE = Date(0)
        @JvmField val INSTANT: Instant = Instant.EPOCH

        init {
            val f = INST_MS.deref() as IFn
            f.invoke(DATE); f.invoke(INSTANT); f.invoke(DATE); f.invoke(INSTANT)
        }
    }

    /** Calls the protocol method on both classes; true when the calls replaced the protocol's method cache. */
    @Operation fun rebuilt(): Boolean {
        val pf = INST_MS.getRawRoot() as AFunction
        val before = pf.__methodImplCache
        pf.invoke(DATE)
        pf.invoke(INSTANT)
        return pf.__methodImplCache !== before
    }
}

class ToolGapIdentityHashTest {
    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                }
            }
        }
    }

    @Test fun classic() {
        val cache = (ToolGapProtocolCacheTest.INST_MS.getRawRoot() as AFunction).__methodImplCache
        println("TOOLGAP warm-up key-hash=${ToolGapPreRunHashMapTest.KEY.hashCode()} " +
            "table-get=${ToolGapPreRunHashMapTest.TABLE[ToolGapPreRunHashMapTest.KEY]} " +
            "protocol-cache: table=${cache.table?.size} map=${cache.map} shift=${cache.shift} mask=${cache.mask}")
        val checks: List<Triple<String, Class<*>, kotlin.reflect.KFunction<*>>> = listOf(
            Triple("G3-prerun-HashMap", ToolGapPreRunHashMapTest::class.java, ToolGapPreRunHashMapTest::get),
            Triple("G3-protocol-cache", ToolGapProtocolCacheTest::class.java, ToolGapProtocolCacheTest::rebuilt),
        )
        val failed = mutableListOf<String>()
        for ((name, cls, op) in checks) {
            val start = System.nanoTime()
            val outcome = try {
                Lincheck.runConcurrentTest(options(op), cls)
                "PASS"
            } catch (t: Throwable) {
                t.printStackTrace(System.out)
                failed += name
                if ("Invalid execution results" in "${t.message}") "FAIL-RESULTS" else "FAIL-OTHER"
            }
            println("TOOLGAP check=$name outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000}")
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap G3 reproduced: $failed")
    }
}
