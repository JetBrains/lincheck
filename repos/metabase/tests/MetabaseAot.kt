// Not a Lincheck test: the one-time AOT compilation of the Clojure code under test into out/classes
// (see tests/resources/hunt/metabase_forms.clj). Run after every full hunt-compile, which empties out/classes:
//   bin/hunt-run repos/metabase MetabaseAot aot 300
import clojure.java.api.Clojure
import java.io.File
import org.junit.Test

class MetabaseAot {
    @Test fun aot() {
        val out = File(MetabaseAot::class.java.protectionDomain.codeSource.location.toURI())
        check(out.isDirectory) { "expected the test classes directory, got $out" }
        Clojure.`var`("clojure.core", "require").invoke(Clojure.read("hunt.metabase-forms"))
        val sections = Clojure.`var`("hunt.metabase-forms", "aot!").invoke(out.path)
        println("AOT sections (line, head, name): $sections")
        for (init in listOf("metabase/types/coercion_hierarchies__init.class", "metabase/util/log/throttle__init.class",
                            "metabase/global_system/system__init.class", "metabase/notification/send__init.class",
                            "java_time/api__init.class")) {
            check(File(out, init).isFile) { "missing $init" }
        }
        println("AOT classes: " + out.walkTopDown().count { it.name.endsWith(".class") })
    }
}
