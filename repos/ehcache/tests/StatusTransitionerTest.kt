// Ehcache 3.12.0 — org.ehcache.core.StatusTransitioner (package-private), the life-cycle state machine of every
// cache and cache manager, used directly: CacheLifecycleTest drives it through a UserManagedCache, which cannot be
// constructed under the event-structure checker and is non-deterministic under the classic one (tool gaps).
// State: an AtomicReference to an InternalStatus.Transition (StatusTransitioner.java:36); a thread that meets
// another thread's unfinished transition waits on it with wait/notifyAll (InternalStatus.java:98-126).
// Contract (UserManagedCache Javadoc): init "@throws IllegalStateException if the UserManagedCache is not
// UNINITIALIZED", close "@throws IllegalStateException if the UserManagedCache is not AVAILABLE"; every cache
// operation calls checkAvailable, which throws IllegalStateException when the status is UNINITIALIZED.
package org.ehcache.core

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class StatusTransitionerTest {
    private val st = StatusTransitioner()

    @Operation fun init(): String = try { st.init().succeeded(); "ok" } catch (e: IllegalStateException) { "ISE" }
    @Operation fun close(): String = try { st.close().succeeded(); "ok" } catch (e: IllegalStateException) { "ISE" }
    @Operation fun status(): String = st.currentStatus().name
    @Operation fun checkAvailable(): String = try { st.checkAvailable(); "ok" } catch (e: IllegalStateException) { "ISE" }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            // 1. Two threads initialise: exactly one may succeed.
            addCustomScenario {
                parallel {
                    thread { actor(StatusTransitionerTest::init) }
                    thread { actor(StatusTransitionerTest::init) }
                }
                post { actor(StatusTransitionerTest::status) }
            }
            // 2. One thread initialises while the other checks availability and reads the status.
            addCustomScenario {
                parallel {
                    thread { actor(StatusTransitionerTest::init) }
                    thread { actor(StatusTransitionerTest::checkAvailable); actor(StatusTransitionerTest::status) }
                }
                post { actor(StatusTransitionerTest::status) }
            }
            // 3. Two threads close an available instance: exactly one may succeed.
            addCustomScenario {
                initial { actor(StatusTransitionerTest::init) }
                parallel {
                    thread { actor(StatusTransitionerTest::close) }
                    thread { actor(StatusTransitionerTest::close) }
                }
                post { actor(StatusTransitionerTest::status) }
            }
            // 4. init against close on a fresh instance.
            addCustomScenario {
                parallel {
                    thread { actor(StatusTransitionerTest::init) }
                    thread { actor(StatusTransitionerTest::close); actor(StatusTransitionerTest::checkAvailable) }
                }
                post { actor(StatusTransitionerTest::status) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Load and initialise the classes on the plain JVM (enum constants, the logger) before the checker starts.
            val warm = StatusTransitioner()
            warm.init().succeeded(); warm.checkAvailable(); warm.currentStatus(); warm.close().succeeded()
        }
    }
}
