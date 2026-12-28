// kotlin-stdlib 2.5.0 — a Lazy published through a plain field, the case the stdlib's comments name:
//   SynchronizedLazyImpl:   "final field to ensure safe publication of 'SynchronizedLazyImpl' itself through
//                            var lazy = lazy() {}"                                     (LazyJVM.kt:69-71)
//   SafePublicationLazyImpl: "Artificial final field to ensure safe publication of 'SafePublicationLazyImpl'
//                            itself through var lazy = lazy() {}"                      (LazyJVM.kt:109-112)
// The constructor writes the non-final `_value = UNINITIALIZED_VALUE` (volatile) and then the final field; a
// reader that got the object through a plain field and reads `_value` before the constructor's write would take
// the default `null` for a value (`null !== UNINITIALIZED_VALUE`) and return it.
//
// Litmus form: a writer stores a new Lazy into a plain field, a reader loads the field and asks for the value.
// Allowed outcomes: "not published" and "V". Four variants: the relocated copies (instrumented) and the shipped
// classes (not instrumented: the checker cannot see their fields, so they cannot show anything).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class LazyHolder {
    var lazy: Lazy<String>? = null
}

/** 0: relocated SYNCHRONIZED, 1: relocated PUBLICATION, 2: shipped SYNCHRONIZED, 3: shipped PUBLICATION. */
fun racyLazyPublication(variant: Int): String {
    val holder = LazyHolder()
    var seen = "unset"
    val writer = thread {
        holder.lazy = when (variant) {
            0 -> hunt.relocated.relocatedSynchronizedLazy { "V" }
            1 -> hunt.relocated.relocatedPublicationLazy { "V" }
            2 -> lazy { "V" }
            else -> lazy(LazyThreadSafetyMode.PUBLICATION) { "V" }
        }
    }
    val reader = thread {
        val l = holder.lazy
        seen = if (l == null) "not published" else {
            val v: Any? = l.value
            v?.toString() ?: "null"
        }
    }
    writer.join()
    reader.join()
    return seen
}

/** Throws on the outcome outside the specification, so that its first execution graph is printed. */
fun requireLazyAllowed(outcome: String): String {
    if (outcome != "not published" && outcome != "V") throw IllegalStateException("racy Lazy returned $outcome")
    return outcome
}

class LazyRacyPublicationTest {
    private val names = listOf("relocated SYNCHRONIZED", "relocated PUBLICATION", "shipped SYNCHRONIZED", "shipped PUBLICATION")

    private fun exploreAll(model: Model) {
        LoadedJars.print()
        val bad = mutableListOf<String>()
        for (variant in 0..3) {
            val v = variant
            val all = explore(model, invocations = 3000) { racyLazyPublication(v) }
            println("== ${names[v]} under $model")
            println(all)
            println(all.stats)
            val outside = all.distinctValues - setOf("not published", "V")
            if (outside.isNotEmpty() || all.failure != null || all.exceptions.isNotEmpty()) {
                bad += "${names[v]}: $outside ${all.exceptions.map { it.toString() }.toSet()} failure=${all.failure != null}"
                val first = explore(model, invocations = 3000, stopOnException = true) {
                    requireLazyAllowed(racyLazyPublication(v))
                }
                println("== first execution outside the specification, ${names[v]} under $model")
                println(first)
            }
        }
        check(bad.isEmpty()) { "outcomes outside the specification under $model: $bad" }
    }

    @Test fun classic() {
        LoadedJars.print()
        for (variant in 0..3) {
            val v = variant
            Lincheck.runConcurrentTest(2000) { requireLazyAllowed(racyLazyPublication(v)) }
        }
    }

    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)
}
