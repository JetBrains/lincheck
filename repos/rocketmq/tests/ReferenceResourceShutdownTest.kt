// RocketMQ 5.5.1 — org.apache.rocketmq.store.ReferenceResource, the reference count that keeps a mapped file
// (DefaultMappedFile, IndexFile) mapped while a reader holds it: hold() / release() / shutdown(interval), and
// cleanup() (the unmapping) once the count reaches zero.
// Intended invariant, in a maintainer's words (upstream issue #1780): it must not be "possible that hold
// returns true and cleanup success".
//
// Scenario 1: one user (hold, look, release) against one shutdown — the single-owner case.
// Scenario 2: a reference is held; two threads call shutdown() at the same time, as two callers of
//             MappedFile.destroy() would (the periodic consume-queue cleaner and an admin command).
import org.apache.rocketmq.store.ReferenceResource
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Counts the cleanup() calls; DefaultMappedFile.cleanup() unmaps the file there. */
class CountingResource : ReferenceResource() {
    @JvmField var cleanups = 0

    override fun cleanup(currentRef: Long): Boolean {
        cleanups++
        return true
    }
}

class ReferenceResourceShutdownTest {
    private val res = CountingResource()

    @Operation
    fun hold(): Boolean = res.hold()

    /** Long.MAX_VALUE: the forced path of a repeated shutdown (ReferenceResource.java:48-52) is never taken. */
    @Operation
    fun shutdown() = res.shutdown(Long.MAX_VALUE)

    /** hold(); look whether cleanup() has run while the reference is held; release(). */
    @Operation
    fun use(): String {
        if (!res.hold()) return "unavailable"
        val cleanedWhileHeld = res.cleanups > 0
        res.release()
        return if (cleanedWhileHeld) "cleaned up while held" else "ok"
    }

    @Operation
    fun cleanups(): Int = res.cleanups

    @Operation
    fun refCount(): Long = res.getRefCount()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ReferenceResourceShutdownTest::use) }
                    thread { actor(ReferenceResourceShutdownTest::shutdown) }
                }
                post {
                    actor(ReferenceResourceShutdownTest::cleanups)
                    actor(ReferenceResourceShutdownTest::refCount)
                }
            }
            addCustomScenario {
                initial { actor(ReferenceResourceShutdownTest::hold) }
                parallel {
                    thread { actor(ReferenceResourceShutdownTest::shutdown) }
                    thread { actor(ReferenceResourceShutdownTest::shutdown) }
                }
                post {
                    actor(ReferenceResourceShutdownTest::cleanups)
                    actor(ReferenceResourceShutdownTest::refCount)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    // shutdown() stores System.currentTimeMillis() into a field (ReferenceResource.java:46); the checkers
    // replace that call by a constant (1337 in the traces), so the scenarios stay deterministic.
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
