// Not a Lincheck test: the one-time AOT compilation of the Clojure code under test into out/classes.
// Run after every full hunt-compile (which empties out/classes):
//   bin/hunt-run repos/logseq LogseqAot aot 300
//
// The model checkers look up the class that declares every static field the analysed code reads with Class.forName
// from the application class loader; classes that Clojure compiles at run time live in its DynamicClassLoader, so that
// lookup fails (found by the penpot agent of this run, see repos/metabase/tests/resources/hunt/metabase_forms.clj).
// AOT-compiled classes are found on the classpath and defined by the application class loader.
// After compiling, the source copies are removed from out/classes, so that `require` can only find the AOT classes.
import clojure.java.api.Clojure
import clojure.lang.RT
import clojure.lang.Symbol
import clojure.lang.Var
import java.io.File
import org.junit.Test

class LogseqAot {
    @Test fun aot() {
        val out = File(LogseqAot::class.java.protectionDomain.codeSource.location.toURI())
        check(out.isDirectory) { "expected the test classes directory, got $out" }
        val compile = Clojure.`var`("clojure.core", "compile")
        Var.pushThreadBindings(RT.map(RT.`var`("clojure.core", "*compile-path*"), out.path))
        try {
            for (ns in listOf("logseq.common.defkeywords", "hunt.defkeywords-fixed")) compile.invoke(Symbol.intern(ns))
        } finally {
            Var.popThreadBindings()
        }
        for (init in listOf("logseq/common/defkeywords__init.class", "logseq/common/defkeywords\$defkeywords.class",
                            "hunt/defkeywords_fixed__init.class", "hunt/defkeywords_fixed\$defkeywords.class")) {
            check(File(out, init).isFile) { "missing $init" }
        }
        for (src in listOf("logseq/common/defkeywords.cljc", "hunt/defkeywords_fixed.clj")) {
            check(File(out, src).delete()) { "could not remove $src" }
        }
        println("AOT classes: " + out.walkTopDown().filter { it.name.endsWith(".class") && "defkeywords" in it.path }
            .map { it.relativeTo(out).path }.sorted().toList())
    }
}
