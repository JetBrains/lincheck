// Verifier's re-run of F3 and F4 (glide cronet-integration 5.0.10, default options) in one JVM, to fit the call budget:
// runs the agent's FindingChromiumNotifyWhileCancelTest.classic() and FindingChromiumStaleCancelTest.classic() and
// prints each Lincheck report. FAIL = both reproduced (as for the agent's finding tests); PASS = at least one did not.
package com.bumptech.glide.integration.cronet

import org.junit.Test

class VerifyChromiumRerunTest {
    private fun rerun(name: String, test: () -> Unit): Boolean {
        val start = System.currentTimeMillis()
        return try {
            test()
            println("==== $name: PASS (${System.currentTimeMillis() - start} ms)")
            false
        } catch (t: Throwable) {
            println("==== $name: FAIL (${System.currentTimeMillis() - start} ms)")
            println(t)
            true
        }
    }

    @Test fun classic() {
        val f3 = rerun("F3 FindingChromiumNotifyWhileCancelTest.classic") { FindingChromiumNotifyWhileCancelTest().classic() }
        val f4 = rerun("F4 FindingChromiumStaleCancelTest.classic") { FindingChromiumStaleCancelTest().classic() }
        println("==== summary: F3 reproduced=$f3, F4 reproduced=$f4")
        if (f3 && f4) throw AssertionError("F3 and F4 both reproduced under classic, see the reports above")
    }
}
