package org.jetbrains.lincheck.jmmhunt

import org.junit.runner.JUnitCore
import org.junit.runner.Request
import kotlin.system.exitProcess

/**
 * Runs one JUnit test method in this JVM and prints a single machine-readable verdict line:
 * `HUNT_RESULT class=<fqn> method=<name> status=PASS|FAIL millis=<n>`.
 */
fun main(args: Array<String>) {
    val (className, methodName) = args
    val start = System.currentTimeMillis()
    val result = JUnitCore().run(Request.method(Class.forName(className), methodName))
    val millis = System.currentTimeMillis() - start
    for (failure in result.failures) {
        println("---- FAILURE: ${failure.testHeader}")
        println(failure.trace)
    }
    val status = if (result.wasSuccessful() && result.runCount > 0) "PASS" else "FAIL"
    println("HUNT_RESULT class=$className method=$methodName status=$status millis=$millis")
    System.out.flush()
    // Lincheck may leave non-daemon threads of a failed or timed-out execution behind.
    exitProcess(if (status == "PASS") 0 else 1)
}
