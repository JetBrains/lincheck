// Verifier's check of the upstream fix of F2 (run with HUNT_JVM_ARGS="-ea"). Master's ECIEncoderSet (#2193, the
// test-only copy ECIEncoderSetFixed) calls the stateless canEncode(char) in canEncode(char, int), but its
// encode(char, int) still asserts encoder.canEncode("" + c) (master ECIEncoderSet.java:207), the stateful
// CharSequence overload, on the shared encoder. MinimalECIInput (Data Matrix with DATA_MATRIX_COMPACT, PDF417 with
// PDF417_AUTO_ECI) calls encode(char, int) (MinimalECIInput.java:301, 330 of 3.5.4). Real threads, four of them,
// each with its own set; one thread first as a control.
package com.google.zxing.common

import org.junit.Test
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

private fun hammerOps(threads: Int, iterations: Int, op: () -> Unit): Map<String, Int> {
    val errors = ConcurrentHashMap<String, AtomicInteger>()
    val start = CountDownLatch(1)
    val workers = List(threads) {
        Thread {
            start.await()
            repeat(iterations) {
                try {
                    op()
                } catch (e: Throwable) {
                    errors.computeIfAbsent("${e.javaClass.name}: ${e.message}") { AtomicInteger() }.incrementAndGet()
                }
            }
        }
    }
    workers.forEach { it.start() }
    start.countDown()
    workers.forEach { it.join() }
    return TreeMap(errors.mapValues { it.value.get() })
}

class VerifyEciMasterAssertTest {
    @Test fun masterUnderEa() {
        val assertsOn = try { assert(false); false } catch (_: AssertionError) { true }
        println("java.version=${System.getProperty("java.version")} kotlin-asserts=$assertsOn " +
            "ECIEncoderSetFixed-asserts=${ECIEncoderSetFixed::class.java.desiredAssertionStatus()}")
        val canEncode = { ECIEncoderSetFixed("\u0100", null, -1).canEncode('\u0100', 1); Unit }
        val encode = { ECIEncoderSetFixed("\u0100", null, -1).encode('\u0100', 1); Unit }
        val c1 = hammerOps(1, 200_000, canEncode)
        println("master canEncode(char, int), 1 thread x 200000: failures $c1")
        val e1 = hammerOps(1, 200_000, encode)
        println("master encode(char, int), 1 thread x 200000: failures $e1")
        val c4 = hammerOps(4, 100_000, canEncode)
        println("master canEncode(char, int), 4 threads x 100000: failures $c4")
        val e4 = hammerOps(4, 100_000, encode)
        println("master encode(char, int), 4 threads x 100000: failures $e4")
        check(c1.isEmpty() && e1.isEmpty()) { "failures without concurrency: the test is wrong" }
        check(c4.isEmpty() && e4.isEmpty()) { "concurrent failures on master: canEncode $c4, encode $e4" }
    }
}
