// penpot/penpot @31c139b4 — not a Lincheck test: compiles the Clojure code under test ahead of time into
// out/classes (hunt/penpot_forms.clj explains why). Run once after hunt-compile, which empties out/classes:
//   bin/hunt-run repos/penpot PenpotAot aot 300
// Must not touch the Penpot object, which loads the namespaces.
//
// It then removes the unreachable bytecode from penpot's own classes (out/classes/app/**). ASM, which the Clojure
// compiler uses with COMPUTE_FRAMES, replaces dead code by a `nop ... athrow` filler, e.g. an `athrow` right
// after a `goto` (ObjectsMap.valAt(Object, Object): `28 goto 35; 31 athrow`). Lincheck's control-flow analysis
// rejects such methods ("Jump edge must be produced by the last opcode of the source block") and then leaves the
// whole class uninstrumented: its fields and monitors become invisible to the checkers (RESULT.md, tool gap G2).
// The filler can never execute, so removing it changes no behaviour; everything else in the class is kept.
import clojure.java.api.Clojure
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.BasicInterpreter
import java.io.File

class PenpotAot {
    @Test fun aot() {
        val classes = File(PenpotAot::class.java.protectionDomain.codeSource.location.toURI())
        val before = classes.walk().count { it.name.endsWith(".class") }
        Clojure.`var`("clojure.core", "require").invoke(Clojure.read("hunt.penpot-forms"))
        val forms = Clojure.`var`("hunt.penpot-forms", "aot!").invoke(classes.path)
        val after = classes.walk().count { it.name.endsWith(".class") }
        check(File(classes, "app/jobs\$should_write_QMARK_.class").isFile) { "app.jobs was not compiled" }
        check(File(classes, "app/common/types/objects_map/ObjectsMap.class").isFile) { "objects-map was not compiled" }
        check(File(classes, "app/util/pointer_map/PointerMap.class").isFile) { "pointer-map was not compiled" }
        println("PENPOT_AOT classes=${after - before} into $classes; app.jobs forms [line name]: $forms")

        var stripped = 0
        File(classes, "app").walk().filter { it.name.endsWith(".class") }.forEach { f ->
            val n = stripUnreachableCode(f)
            if (n > 0) {
                stripped++
                println("PENPOT_STRIP ${f.relativeTo(classes)}: $n unreachable instruction(s) removed")
            }
        }
        println("PENPOT_STRIP classes=$stripped")
    }

    /** Removes the instructions no path reaches (and the frames and line numbers among them); returns their number. */
    private fun stripUnreachableCode(classFile: File): Int {
        val node = ClassNode()
        ClassReader(classFile.readBytes()).accept(node, ClassReader.EXPAND_FRAMES)
        var removed = 0
        for (m in node.methods) {
            if (m.instructions.size() == 0) continue
            val frames = Analyzer(BasicInterpreter()).analyze(node.name, m)
            val insns = m.instructions.toArray()
            for (i in insns.indices) {
                val insn = insns[i]
                if (frames[i] == null && insn !is LabelNode) {
                    m.instructions.remove(insn)
                    if (insn.opcode >= 0) removed++
                }
            }
            // An exception range left without instructions would be an illegal (empty) range.
            m.tryCatchBlocks.removeIf { tcb ->
                generateSequence(tcb.start.next) { it.next }.takeWhile { it !== tcb.end }.none { it.opcode >= 0 }
            }
        }
        if (removed > 0) {
            val writer = ClassWriter(0)
            node.accept(writer)
            classFile.writeBytes(writer.toByteArray())
        }
        return removed
    }
}
