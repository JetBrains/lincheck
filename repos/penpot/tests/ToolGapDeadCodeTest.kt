// Tool gaps G2 and G5 (penpot verifier), under the classic checker, no penpot code.
//
// G2: a method with unreachable code makes Lincheck's control-flow analysis throw, and the transformer then leaves
// the whole class uninstrumented. ASM with COMPUTE_FRAMES (which the Clojure compiler uses) replaces dead code by a
// `nop ... athrow` filler. Lincheck takes the leaders of basic blocks only from the edges of reachable code
// (BasicBlockControlFlowGraph.toBasicBlockGraph), so the filler after a `goto` joins the goto's block, and
// validateEdgeInvariants rejects it: "Jump edge must be produced by the last opcode of the source block";
// LincheckClassFileTransformer.doTransform catches it and returns the original bytes.
// Two classes generated with ASM, identical but for a `goto` over two dead instructions at the start of `accept`,
// increment a plain field of a ToolGapCell: `cell.v = cell.v + 1`. Two concurrent increments can lose one, and the
// classic checker should find it in both:
//   ToolGapDeadCodeControl: toolgap.IncLive      — expected FAIL (the lost update is found);
//   ToolGapDeadCodeDead:    toolgap.IncDeadCode  — FAIL if instrumented; PASS means the class ran uninstrumented.
//
// G5: clojure.lang.AFn cannot be instrumented (MethodTooLargeException in applyToHelper), so the whole class is left
// uninstrumented. Does that hide the accesses of a function called through `applyTo`?
//   ToolGapAFnApplyTest: the same increment in the `invoke(Object)` of a Kotlin AFn subclass, called through the
//                        inherited AFn.applyTo -> applyToHelper. FAIL means the accesses stay visible.
//
// The @Test methods fail when a gap reproduces as a false result: `classic` (G2 and G5) when the control fails and
// the dead-code variant passes, or when the AFn variant passes; `afn` (G5 alone) when the AFn variant passes.
// Both first run the AFn path once outside the checker: without that, clojure.lang.RT is initialised inside the
// analysed code (AFn.applyToHelper uses RT), which loads the whole Clojure runtime there and is reported as a hang
// (the verifier's first run, out/verify-logs/ToolGapDeadCodeTest.classic.log).
import clojure.lang.AFn
import clojure.lang.PersistentList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes.*
import java.util.function.Consumer

class ToolGapCell {
    @JvmField var v: Int = 0
}

/** Generates `toolgap.<name> implements Consumer { accept(o) { [goto L; iconst_0; pop; L:] c = (ToolGapCell) o; c.v = c.v + 1 } }`. */
object ToolGapIncGenerator {
    private const val CELL = "ToolGapCell"

    fun bytes(internalName: String, deadCode: Boolean): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES)
        cw.visit(V17, ACC_PUBLIC or ACC_SUPER, internalName, null, "java/lang/Object", arrayOf("java/util/function/Consumer"))
        cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null).apply {
            visitCode()
            visitVarInsn(ALOAD, 0)
            visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        cw.visitMethod(ACC_PUBLIC, "accept", "(Ljava/lang/Object;)V", null, null).apply {
            visitCode()
            if (deadCode) {
                val live = Label()
                visitJumpInsn(GOTO, live)
                visitInsn(ICONST_0) // unreachable: ASM writes `nop; athrow` in place of these two bytes
                visitInsn(POP)
                visitLabel(live)
            }
            visitVarInsn(ALOAD, 1)
            visitTypeInsn(CHECKCAST, CELL)
            visitVarInsn(ASTORE, 2)
            visitVarInsn(ALOAD, 2)
            visitVarInsn(ALOAD, 2)
            visitFieldInsn(GETFIELD, CELL, "v", "I")
            visitInsn(ICONST_1)
            visitInsn(IADD)
            visitFieldInsn(PUTFIELD, CELL, "v", "I")
            visitInsn(RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }
        cw.visitEnd()
        return cw.toByteArray()
    }

    @Suppress("UNCHECKED_CAST")
    fun load(name: String, deadCode: Boolean): Consumer<Any?> {
        val loader = ToolGapByteLoader(ToolGapIncGenerator::class.java.classLoader)
        val cls = loader.define("toolgap.$name", bytes("toolgap/$name", deadCode))
        return cls.getDeclaredConstructor().newInstance() as Consumer<Any?>
    }
}

class ToolGapDeadCodeControl {
    companion object { @JvmField val INC: Consumer<Any?> = ToolGapIncGenerator.load("IncLive", deadCode = false) }
    private val cell = ToolGapCell()
    @Operation fun inc() { INC.accept(cell) }
    @Operation fun get(): Int = cell.v
}

class ToolGapDeadCodeDead {
    companion object { @JvmField val INC: Consumer<Any?> = ToolGapIncGenerator.load("IncDeadCode", deadCode = true) }
    private val cell = ToolGapCell()
    @Operation fun inc() { INC.accept(cell) }
    @Operation fun get(): Int = cell.v
}

class ToolGapIncFn(private val cell: ToolGapCell) : AFn() {
    override fun invoke(arg1: Any?): Any? {
        cell.v = cell.v + 1
        return null
    }
}

class ToolGapAFnApplyTest {
    private val cell = ToolGapCell()
    private val fn = ToolGapIncFn(cell)
    /** `(apply fn [1])` without clojure.core: AFn.applyTo -> AFn.applyToHelper -> fn.invoke(1). */
    @Operation fun inc() { fn.applyTo(PersistentList(1L)) }
    @Operation fun get(): Int = cell.v
}

class ToolGapDeadCodeTest {
    private fun options(inc: kotlin.reflect.KFunction<*>, get: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(inc) }
                    thread { actor(inc) }
                }
                post { actor(get) }
            }
        }
    }

    private fun outcome(name: String, cls: Class<*>, inc: kotlin.reflect.KFunction<*>, get: kotlin.reflect.KFunction<*>): String {
        val start = System.nanoTime()
        val outcome = try {
            Lincheck.runConcurrentTest(options(inc, get), cls)
            "PASS"
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            val text = "$t ${t.message}"
            when {
                "Invalid execution results" in text -> "FAIL-RESULTS"
                "ClassNotFoundException" in text -> "FAIL-CNFE"
                "hung" in text || "deadlock" in text.lowercase() -> "FAIL-HANG"
                else -> "FAIL-OTHER"
            }
        }
        println("TOOLGAP check=$name outcome=$outcome millis=${(System.nanoTime() - start) / 1_000_000}")
        return outcome
    }

    /** Initialises clojure.lang.RT (and loads clojure.core) outside the checker. */
    private fun warmUpAFn() = ToolGapIncFn(ToolGapCell()).applyTo(PersistentList(1L))

    @Test fun afn() {
        println("TOOLGAP warm-up afn=${warmUpAFn()}")
        val afn = outcome("G5-AFn-applyTo", ToolGapAFnApplyTest::class.java, ToolGapAFnApplyTest::inc, ToolGapAFnApplyTest::get)
        if (afn == "PASS") throw AssertionError("tool gap G5 reproduced: the accesses of a function called through AFn.applyTo were invisible")
    }

    @Test fun classic() {
        println("TOOLGAP warm-up live=${ToolGapDeadCodeControl.INC.javaClass.name} dead=${ToolGapDeadCodeDead.INC.javaClass.name} afn=${warmUpAFn()}")
        val control = outcome("G2-control-IncLive", ToolGapDeadCodeControl::class.java, ToolGapDeadCodeControl::inc, ToolGapDeadCodeControl::get)
        val dead = outcome("G2-dead-code-IncDeadCode", ToolGapDeadCodeDead::class.java, ToolGapDeadCodeDead::inc, ToolGapDeadCodeDead::get)
        val afn = outcome("G5-AFn-applyTo", ToolGapAFnApplyTest::class.java, ToolGapAFnApplyTest::inc, ToolGapAFnApplyTest::get)
        val gaps = buildList {
            if (control == "FAIL-RESULTS" && dead == "PASS") add("G2: the dead-code class ran uninstrumented and its lost update was missed")
            if (afn == "PASS") add("G5: the accesses of a function called through AFn.applyTo were invisible")
        }
        println("TOOLGAP summary control=$control dead=$dead afn=$afn")
        if (gaps.isNotEmpty()) throw AssertionError("tool gap reproduced: $gaps")
    }
}
