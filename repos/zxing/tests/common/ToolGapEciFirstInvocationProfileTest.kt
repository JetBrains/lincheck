// Verifier's probe of tool gap G1: where does the first invocation of FindingEciSharedEncoderTest's scenario spend
// more than Lincheck's default invocation timeout of 30 s? The scenario (probe() || probe(), each probe builds its
// own ECIEncoderSet for "\u0100" and calls canEncode('\u0100', 1)) runs for one invocation with a 120 s timeout,
// while a plain sampler thread, started outside Lincheck, records the stacks of the RUNNABLE threads every 250 ms.
// At the end the test prints the elapsed time and the most frequent stacks (top 40 frames).
package com.google.zxing.common

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ToolGapEciFirstInvocationProfileTest {
    companion object {
        init {
            ECIEncoderSet("\u0100", null, -1)
        }
    }

    @Operation fun probe(): Boolean = ECIEncoderSet("\u0100", null, -1).canEncode('\u0100', 1)

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 120_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapEciFirstInvocationProfileTest::probe) }
                    thread { actor(ToolGapEciFirstInvocationProfileTest::probe) }
                }
            }
        }
    }

    @Test fun profile() {
        val samples = ConcurrentHashMap<String, AtomicInteger>()
        val firstSeen = ConcurrentHashMap<String, Long>()
        val stop = AtomicBoolean(false)
        val t0 = System.nanoTime()
        val sampler = Thread {
            val self = Thread.currentThread()
            while (!stop.get()) {
                for ((thread, frames) in Thread.getAllStackTraces()) {
                    if (thread === self || thread.state != Thread.State.RUNNABLE || frames.isEmpty()) continue
                    if (thread.name in setOf("Reference Handler", "Signal Dispatcher", "Finalizer", "Common-Cleaner")) continue
                    val key = thread.name.replace(Regex("\\d+"), "#") + "\n" +
                        frames.take(40).joinToString("\n") { "    at $it" }
                    samples.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()
                    firstSeen.putIfAbsent(key, (System.nanoTime() - t0) / 1_000_000)
                }
                try { Thread.sleep(250) } catch (_: InterruptedException) { return@Thread }
            }
        }
        sampler.isDaemon = true
        sampler.start()
        var failure: Throwable? = null
        try {
            Lincheck.runConcurrentTest(options(), this::class.java)
        } catch (t: Throwable) {
            failure = t
        } finally {
            stop.set(true)
            sampler.join()
        }
        println("elapsed ms: ${(System.nanoTime() - t0) / 1_000_000}; samples: ${samples.values.sumOf { it.get() }}")
        // Histogram of the first Lincheck/JDK frame below the top, to see the hot loop at a glance.
        val byTop = HashMap<String, Int>()
        for ((key, count) in samples) {
            val lines = key.lines()
            val top = lines.drop(1).take(3).joinToString(" | ") { it.trim() }
            byTop.merge(lines[0] + " :: " + top, count.get(), Int::plus)
        }
        println("== top frames by sample count")
        byTop.entries.sortedByDescending { it.value }.take(15).forEach { println("${it.value}\t${it.key}") }
        println("== most frequent full stacks")
        samples.entries.sortedByDescending { it.value.get() }.take(6).forEach {
            println("-- ${it.value.get()} samples, first at ${firstSeen[it.key]} ms: ${it.key}")
        }
        failure?.let { throw it }
    }
}
