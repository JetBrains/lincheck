// Tool gap G1 (penpot verifier): a class that the application class loader cannot find by name crashes the
// model checkers at its first static field read.
//
// For every field read in analysed code, ManagedStrategy.beforeReadField calls SnapshotTracker.trackField with the
// accessing class's *name*; SnapshotTracker.getDeclaringClass turns the name back into a class with
// ClassCache.forName, i.e. Class.forName(name) from Lincheck's own class loader (Reflection.kt:32-33,
// SnapshotTracker.kt:67-73, 279-281 of the kit's Lincheck, experimental build). A class defined by another loader is not
// found: ClassNotFoundException. Two variants, no penpot code, run under the classic checker:
//   ToolGapEvalFnTest:      a Clojure fn compiled at run time by `eval` (defined by clojure.lang.DynamicClassLoader);
//                           its body reads the Var constants `const__N`, static final fields of its own class.
//   ToolGapChildLoaderTest: no Clojure; a class defined by a plain child class loader (a renamed copy of
//                           ToolGapStaticReadTemplate) whose method reads its own static field.
// The @Test method fails when the gap reproduces (a run that ends with ClassNotFoundException).
import clojure.java.api.Clojure
import clojure.lang.Atom
import clojure.lang.IFn
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.SimpleRemapper
import java.util.function.IntSupplier

/** Copied under another name into a child class loader; [getAsInt] reads the static field [BOX]. */
object ToolGapStaticReadTemplate : IntSupplier {
    @JvmField val BOX = IntArray(3)
    override fun getAsInt(): Int = BOX.size
}

class ToolGapByteLoader(parent: ClassLoader) : ClassLoader(parent) {
    fun define(name: String, bytes: ByteArray): Class<*> = defineClass(name, bytes, 0, bytes.size)
}

class ToolGapEvalFnTest {
    companion object {
        /** `(fn [a] (swap! a inc))`, compiled at run time: its class lives in a DynamicClassLoader. */
        @JvmField val EVAL_FN: IFn =
            Clojure.`var`("clojure.core", "eval").invoke(Clojure.read("(fn [a] (swap! a inc))")) as IFn
    }

    private val atom = Atom(0L)

    @Operation fun inc(): Any? = EVAL_FN.invoke(atom)
}

class ToolGapChildLoaderTest {
    companion object {
        @JvmField val HIDDEN: IntSupplier = run {
            val template = ToolGapStaticReadTemplate::class.java.name.replace('.', '/')
            val bytes = ToolGapStaticReadTemplate::class.java.getResourceAsStream("/$template.class")!!.readBytes()
            val writer = ClassWriter(0)
            ClassReader(bytes).accept(ClassRemapper(writer, SimpleRemapper(template, "toolgap/HiddenStaticRead")), 0)
            val cls = ToolGapByteLoader(ToolGapChildLoaderTest::class.java.classLoader)
                .define("toolgap.HiddenStaticRead", writer.toByteArray())
            check(runCatching { Class.forName("toolgap.HiddenStaticRead") }.isFailure)
            cls.getField("INSTANCE").get(null) as IntSupplier
        }
    }

    @Operation fun read(): Int = HIDDEN.getAsInt()
}

class ToolGapChildLoaderStaticReadTest {
    private fun options(cls: Class<*>, op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                    thread { actor(op) }
                }
            }
        }
    }

    @Test fun classic() {
        // Both run once outside the checker first (class initialisation, Clojure compilation, the copied class).
        println("TOOLGAP warm-up eval-fn=${ToolGapEvalFnTest.EVAL_FN.invoke(Atom(0L))} " +
            "eval-fn-loader=${ToolGapEvalFnTest.EVAL_FN.javaClass.classLoader} " +
            "child-loader-read=${ToolGapChildLoaderTest.HIDDEN.getAsInt()} " +
            "child-loader=${ToolGapChildLoaderTest.HIDDEN.javaClass.classLoader}")
        val checks: List<Triple<String, Class<*>, kotlin.reflect.KFunction<*>>> = listOf(
            Triple("eval-fn", ToolGapEvalFnTest::class.java, ToolGapEvalFnTest::inc),
            Triple("child-loader", ToolGapChildLoaderTest::class.java, ToolGapChildLoaderTest::read),
        )
        val reproduced = mutableListOf<String>()
        for ((name, cls, op) in checks) {
            val start = System.nanoTime()
            val outcome = try {
                Lincheck.runConcurrentTest(options(cls, op), cls)
                "PASS"
            } catch (t: Throwable) {
                t.printStackTrace(System.out)
                if (generateSequence(t) { it.cause }.any { it is ClassNotFoundException } ||
                    "$t ${t.message}".contains("ClassNotFoundException")) reproduced += name
                "FAIL ${t.javaClass.name}"
            }
            println("TOOLGAP check=$name outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000}")
        }
        if (reproduced.isNotEmpty()) throw AssertionError("tool gap G1 reproduced (ClassNotFoundException): $reproduced")
    }
}
