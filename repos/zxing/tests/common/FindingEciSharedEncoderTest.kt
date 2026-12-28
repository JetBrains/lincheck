// ZXing core 3.5.4 — com.google.zxing.common.ECIEncoderSet keeps one static list of CharsetEncoder instances
// (ECIEncoderSet.java:43-74), and every ECIEncoderSet whose input needs one of them stores the shared instance in its
// own encoders array (lines 107-111, 131-135). canEncode(char, int) calls encoder.canEncode("" + c)
// (lines 181-185): the CharSequence overload, which the JDK implements with the encoder's mutable state machine
// (CharsetEncoder.canEncode(CharBuffer): reset, encode, flush, reset). CharsetEncoder: "Instances of this class are
// not safe for use by multiple concurrent threads." Two threads that build their own ECIEncoderSet for text with a
// character such as U+0100 (ISO-8859-4) therefore drive one shared encoder at the same time. The public paths are
// QRCodeWriter with QR_COMPACT (qrcode.encoder.MinimalEncoder), DataMatrixWriter with DATA_MATRIX_COMPACT and
// PDF417Writer with PDF417_AUTO_ECI (common.MinimalECIInput).
//
// classic/sc/jmm: the Lincheck scenario probe() || probe(). Lincheck does not instrument java.nio.charset.* or
// sun.nio.cs.*, so each canEncode call runs as one step and the checkers cannot see the race (a false pass).
// stress/stressFixed: real threads on the JVM, the evidence. stressFixed runs the same probe on the pinned master's
// ECIEncoderSet (java-src/com/google/zxing/common/ECIEncoderSetFixed.java, #2193), whose canEncode(char, int) calls
// the char overload; the JDK's single- and double-byte encoders implement that one without touching the state.
package com.google.zxing.common

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** U+0100 LATIN CAPITAL LETTER A WITH MACRON: not in ISO-8859-1; the first shared encoder that has it is ISO-8859-4. */
private const val TEXT = "\u0100"
private const val QR_TEXT = "\u0100\u0100\u0100 zxing 123"

/**
 * Runs [op] [iterations] times in each of [threads] real threads, started together,
 * and counts the failures by exception class and message ("returned false" when [op] returns false).
 */
private fun hammer(threads: Int, iterations: Int, op: () -> Boolean): Map<String, Int> {
    val errors = ConcurrentHashMap<String, AtomicInteger>()
    val start = CountDownLatch(1)
    val workers = List(threads) {
        Thread {
            start.await()
            for (i in 0 until iterations) {
                val key = try {
                    if (op()) null else "returned false"
                } catch (e: Throwable) {
                    "${e.javaClass.name}: ${e.message}"
                }
                if (key != null) errors.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()
            }
        }
    }
    workers.forEach { it.start() }
    start.countDown()
    workers.forEach { it.join() }
    return TreeMap(errors.mapValues { it.value.get() })
}

class FindingEciSharedEncoderTest {
    companion object {
        // The static initialiser of ECIEncoderSet builds the shared list here, once, outside the checked executions.
        init {
            val set = ECIEncoderSet(TEXT, null, -1)
            check(set.length() == 4 && set.getCharsetName(1) == "ISO-8859-4") {
                "unexpected encoder set: ${(0 until set.length()).map { set.getCharsetName(it) }}"
            }
        }
    }

    /** Builds a private ECIEncoderSet; only the static encoder list is shared between threads. */
    @Operation fun probe(): Boolean = ECIEncoderSet(TEXT, null, -1).canEncode('\u0100', 1)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingEciSharedEncoderTest::probe) }
                    thread { actor(FindingEciSharedEncoderTest::probe) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /** Real threads, release 3.5.4: one thread (control), then four threads; the direct probe and QRCodeWriter. */
    @Test fun stress() {
        val shared = ECIEncoderSet(TEXT, null, -1)
        println("java.version=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()}")
        println("encoders of ECIEncoderSet(\"\\u0100\"): ${(0 until shared.length()).map { shared.getCharsetName(it) }}")
        val probe = { ECIEncoderSet(TEXT, null, -1).canEncode('\u0100', 1) }
        val hints = mapOf(EncodeHintType.QR_COMPACT to true)
        val qr = { QRCodeWriter().encode(QR_TEXT, BarcodeFormat.QR_CODE, 0, 0, hints).width > 0 }

        val probe1 = hammer(1, 400_000, probe)
        println("probe, 1 thread x 400000: failures $probe1")
        val qr1 = hammer(1, 20_000, qr)
        println("QRCodeWriter.encode(QR_COMPACT), 1 thread x 20000: failures $qr1")
        val probe4 = hammer(4, 100_000, probe)
        println("probe, 4 threads x 100000: failures $probe4")
        val qr4 = hammer(4, 5_000, qr)
        println("QRCodeWriter.encode(QR_COMPACT), 4 threads x 5000: failures $qr4")

        check(probe1.isEmpty() && qr1.isEmpty()) { "failures without concurrency: the stress test is wrong" }
        check(probe4.isEmpty() && qr4.isEmpty()) { "concurrent failures: probe $probe4, QRCodeWriter $qr4" }
    }

    /** Real threads, the pinned master's ECIEncoderSet (renamed copy): the same probe, four threads. */
    @Test fun stressFixed() {
        println("java.version=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()}")
        val fixed = ECIEncoderSetFixed(TEXT, null, -1)
        println("encoders of ECIEncoderSetFixed(\"\\u0100\"): ${(0 until fixed.length()).map { fixed.getCharsetName(it) }}")
        val probe4 = hammer(4, 100_000) { ECIEncoderSetFixed(TEXT, null, -1).canEncode('\u0100', 1) }
        println("fixed probe, 4 threads x 100000: failures $probe4")
        check(probe4.isEmpty()) { "concurrent failures of the master version: $probe4" }
    }
}
