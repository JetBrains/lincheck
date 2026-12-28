// alibaba/p3c @ 6c59c8c (com.alibaba.p3c:p3c-pmd:2.1.1, the same sources) — fixtures of the MethodTooLongRule tests.
import com.alibaba.p3c.pmd.lang.java.rule.AbstractAliRule
import com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule
import net.sourceforge.pmd.PMD
import net.sourceforge.pmd.PMDConfiguration
import net.sourceforge.pmd.RuleContext
import net.sourceforge.pmd.lang.LanguageRegistry
import net.sourceforge.pmd.lang.LanguageVersion
import net.sourceforge.pmd.lang.java.JavaLanguageModule
import net.sourceforge.pmd.lang.java.ast.ASTCompilationUnit
import java.io.StringReader
import java.util.Collections

/**
 * Two parsed Java files whose method `a()` / `b()` spans 81 lines (MethodTooLongRule's limit is 80, comment lines
 * not counted):
 *
 * - `A.java`: one comment line inside the method, so 80 counted lines: no violation;
 * - `B.java`: no comment, so 81 counted lines: one violation;
 * - `C.java`: a two-line method `c()` without comments: never a violation.
 *
 * The ASTs are built in this object's static initializer, outside the checkers, the way PMD's
 * `SourceCodeProcessor.processSource` (6.15.0) prepares them: parse, qualified names, symbol table.
 * Each test thread analyses its own file, so in the custom scenarios the threads share only the rule object.
 */
object P3cFixtures {
    @JvmField val JAVA: LanguageVersion = LanguageRegistry.getLanguage(JavaLanguageModule.NAME).defaultVersion
    @JvmField val A: ASTCompilationUnit = parse(source("A", "a", comment = true))
    @JvmField val B: ASTCompilationUnit = parse(source("B", "b", comment = false))
    @JvmField val C: ASTCompilationUnit = parse("class C {\n    void c() {\n    }\n}\n")

    /** Line 1 class, line 2 method header, line 3 comment or blank, lines 4..81 blank, line 82 `}`, line 83 `}`. */
    private fun source(cls: String, method: String, comment: Boolean): String {
        val sb = StringBuilder()
        sb.append("class ").append(cls).append(" {\n")
        sb.append("    void ").append(method).append("() {\n")
        sb.append(if (comment) "        // note\n" else "\n")
        for (line in 4..81) sb.append("\n")
        sb.append("    }\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun parse(src: String): ASTCompilationUnit {
        val config = PMDConfiguration()
        val handler = JAVA.languageVersionHandler
        val root = PMD.parserFor(JAVA, config).parse("n/a", StringReader(src)) as ASTCompilationUnit
        handler.getQualifiedNameResolutionFacade(config.classLoader).start(root)
        handler.getSymbolFacade(config.classLoader).start(root)
        return root
    }

    /**
     * Applies [rule] to [cu] the way PMD's `RuleSet.apply` does (`rule.apply(acuList, ctx)`, RuleSet.java:499) and
     * returns the number of violations reported for that file.
     *
     * [fileName] decides what `AbstractAliRule.visit` (AbstractAliRule.java:44-60) does before the rule's own visit:
     * - `"n/a"`: its unit-test path, a full type resolution (FixClassTypeResolver) on every call;
     * - `"A.java"`, `"B.java"`, `"C.java"`: its plugin path, type resolution only if `TYPE_RESOLVER_MAP` has no
     *   entry `fileName + "-" + node.hashCode()`; [warmUp] creates the entries, see [seedTypeResolverCache].
     * MethodTooLongRule's result does not depend on types.
     */
    @JvmStatic fun violations(rule: MethodTooLongRule, cu: ASTCompilationUnit, fileName: String): Int {
        val ctx = RuleContext()
        ctx.languageVersion = JAVA
        ctx.sourceCodeFilename = fileName
        rule.apply(Collections.singletonList(cu), ctx)
        return ctx.report.size()
    }

    /**
     * Inside the checkers `Object.hashCode()` of an object without its own `hashCode` returns 0
     * (`Injections.hashCodeDeterministic` / `identityHashCodeDeterministic`), so `AbstractAliRule.visit` looks up the
     * keys `"A.java-0"`, `"B.java-0"` and `"C.java-0"`. Creating them here, outside the checkers, puts the rule in the
     * state it is in for a file whose cached AST has already been type-resolved, and keeps the static map unchanged
     * during the checkers' executions (no state carried from one execution to the next). Test setup through
     * reflection only; the library's code is unchanged.
     */
    @Suppress("UNCHECKED_CAST")
    private fun seedTypeResolverCache() {
        val field = AbstractAliRule::class.java.getDeclaredField("TYPE_RESOLVER_MAP")
        field.isAccessible = true
        val map = field.get(null) as MutableMap<String, Boolean>
        map["A.java-0"] = true
        map["B.java-0"] = true
        map["C.java-0"] = true
    }

    /** Builds the fixtures and warms PMD's static state outside the checkers; checks the sequential results. */
    @JvmStatic fun warmUp() {
        for (name in arrayOf("n/a", "real")) {
            val fa = if (name == "n/a") name else "A.java"
            val fb = if (name == "n/a") name else "B.java"
            val a = violations(MethodTooLongRule(), A, fa)
            val b = violations(MethodTooLongRule(), B, fb)
            check(a == 0 && b == 1) { "unexpected sequential results: A=$a B=$b (expected A=0 B=1)" }
            val shared = MethodTooLongRule()
            check(violations(shared, A, fa) == 0 && violations(shared, B, fb) == 1 && violations(shared, A, fa) == 0) {
                "a reused rule object gives other sequential results"
            }
        }
        check(violations(MethodTooLongRule(), C, "C.java") == 0) { "unexpected sequential result for C" }
        seedTypeResolverCache()
    }
}
