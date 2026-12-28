// openapi-generator 7.28.0 — the static name caches shared by every generator in the JVM, checked sequentially
// (plain JUnit, no Lincheck: the problem needs no interleaving). GenerateBatch runs generators on a thread pool in
// one JVM, and Gradle/Maven daemons keep the caches between builds, so one generator's cached names reach another.
//
// 1. StringUtils.escape caches by (name, replacementMap.keySet(), charactersToAllow, appendToReplacement)
//    (StringUtils.java:264, EscapedNameOptions 213-249): the replacement *values* are not part of the key.
//    PythonClientCodegen maps "." to "Dot" (PythonClientCodegen.java:287), every other generator to "Period"
//    (DefaultCodegen.java:2258); AbstractPythonCodegen.java:1288 and AbstractDartCodegen.java:442 make the same call.
// 2. DefaultCodegen.sanitizeName caches by (name, removeCharRegEx, exceptions) (DefaultCodegen.java:6984-6986) in a
//    static cache, but the result also depends on the instance's allowUnicodeIdentifiers flag (line 7022).
import org.junit.Test
import org.openapitools.codegen.DefaultCodegen
import org.openapitools.codegen.utils.StringUtils

/** Exposes a generator's special-character replacement map (a protected field of DefaultCodegen). */
class ReplacementProbe : DefaultCodegen() {
    val replacements: MutableMap<String, String> get() = specialCharReplacements
}

class NameCacheKeyTest {
    @Test fun crossGeneratorPollution() {
        val rows = mutableListOf<Triple<String, String, String>>()   // what, expected, observed
        val period = ReplacementProbe().replacements                 // "." -> "Period", as Dart uses it
        val dot = ReplacementProbe().replacements.also { it["."] = "Dot" }   // as PythonClientCodegen.processOpts
        val allow = listOf("_")

        // Each generator alone, on a word no one has escaped yet: the expected results.
        rows += Triple("escape(\"x.y\", Period map) first", "xPeriod_y", StringUtils.escape("x.y", period, allow, "_"))
        rows += Triple("escape(\"u.v\", Dot map) first", "uDot_v", StringUtils.escape("u.v", dot, allow, "_"))
        // The same words through the other generator's map, a moment later in the same JVM.
        rows += Triple("escape(\"x.y\", Dot map) after Period", "xDot_y", StringUtils.escape("x.y", dot, allow, "_"))
        rows += Triple("escape(\"u.v\", Period map) after Dot", "uPeriod_v", StringUtils.escape("u.v", period, allow, "_"))

        val unicode = DefaultCodegen().apply { allowUnicodeIdentifiers = true }
        val ascii = DefaultCodegen()
        rows += Triple("sanitizeName(\"café\") unicode first", "café", unicode.sanitizeName("café"))
        rows += Triple("sanitizeName(\"naïve\") ascii first", "nave", ascii.sanitizeName("naïve"))
        rows += Triple("sanitizeName(\"café\") ascii after unicode", "caf", ascii.sanitizeName("café"))
        rows += Triple("sanitizeName(\"naïve\") unicode after ascii", "naïve", unicode.sanitizeName("naïve"))

        rows.forEach { (what, expected, observed) ->
            println("${if (expected == observed) "ok   " else "WRONG"} $what: expected $expected, observed $observed")
        }
        val wrong = rows.filter { it.second != it.third }
        check(wrong.isEmpty()) { "${wrong.size} of ${rows.size} results came from another generator's cache entry" }
    }
}
