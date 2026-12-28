// jackson-core 2.23.0 — ByteQuadsCanonicalizer: two parsers learn different field names at the same time and both
// merge back into the root (mergeChild, ByteQuadsCanonicalizer.java:409-429); afterwards a third parser reads the
// root's table. Losing one of the two names is allowed (the CAS of line 428 replaces the whole table, and a child
// whose count equals the root's returns at line 416); a wrong name, an exception, or a root that lost both is not.
package com.fasterxml.jackson.core.sym

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class ByteQuadsMergeLitmusTest {
    private fun outcomes(model: Model): Set<Pair<String?, String?>> {
        val e = explore(model) {
            val root = ByteQuadsCanonicalizer.createRoot(SEED)
            val t1 = thread { parseName(root, 2) }
            val t2 = thread { parseName(root, 3) }
            t1.join(); t2.join()
            val reader = root.makeChild(CANONICALIZE_ONLY)
            Pair(reader.findName(2), reader.findName(3))
        }
        println(e)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        val allowed = setOf<Pair<String?, String?>>(Pair("n2", null), Pair(null, "n3"), Pair("n2", "n3"))
        check(e.distinctValues.all { it in allowed }) { "unexpected outcomes: ${e.distinctValues}" }
        return e.distinctValues
    }

    @Test fun sc() { outcomes(Model.SC) }
    @Test fun jmm() { outcomes(Model.JMM) }

    companion object {
        init {
            val warm = ByteQuadsCanonicalizer.createRoot(SEED)
            check(parseName(warm, 2) == "n2" && parseName(warm, 3) == "n3")
            check(warm.makeChild(CANONICALIZE_ONLY).findName(3) == "n3")
        }
    }
}
