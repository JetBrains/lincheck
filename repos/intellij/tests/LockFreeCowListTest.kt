// JetBrains/intellij-community c181c0d2 — com.intellij.util.containers.LockFreeCopyOnWriteArrayList
// (the list behind ContainerUtil.createLockFreeCopyOnWriteList / createConcurrentList, EventDispatcher,
// DisposableWrapperList): a volatile array replaced by compareAndSet.
// The class is package-private upstream ("don't expose LockFreeCopyOnWriteArrayList"), so the tests sit in its
// package and call its constructor directly instead of going through the 112 KB ContainerUtil.
package com.intellij.util.containers

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Linearizability of the single-CAS operations, with the test class itself as the sequential specification.
 * Index-based operations other than add(0, e) are left out: with a concurrently shrinking list they end in an
 * out-of-bounds array access, which the event-structure checker does not survive.
 */
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class LockFreeCowListTest {
    private val list = LockFreeCopyOnWriteArrayList<Int>()

    @Operation fun add(@Param(name = "v") v: Int): Boolean = list.add(v)
    @Operation fun addFirst(@Param(name = "v") v: Int) = list.add(0, v)
    @Operation fun addIfAbsent(@Param(name = "v") v: Int): Boolean = list.addIfAbsent(v)
    @Operation fun remove(@Param(name = "v") v: Int): Boolean = list.remove(v)   // List.remove(Object)
    @Operation fun contains(@Param(name = "v") v: Int): Boolean = list.contains(v)
    @Operation fun indexOf(@Param(name = "v") v: Int): Int = list.indexOf(v)
    @Operation fun size(): Int = list.size
    @Operation fun snapshot(): String = list.toString()
    @Operation fun clear() = list.clear()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // Two writers whose CASes collide, each followed by a read of what it must now see.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread {
                            actor(LockFreeCowListTest::add, 1)
                            actor(LockFreeCowListTest::remove, 1)
                        }
                        thread {
                            actor(LockFreeCowListTest::addIfAbsent, 1)
                            actor(LockFreeCowListTest::contains, 1)
                        }
                    }
                    post { actor(LockFreeCowListTest::snapshot) }
                }
                addCustomScenario {
                    initial {
                        actor(LockFreeCowListTest::add, 1)
                        actor(LockFreeCowListTest::add, 2)
                    }
                    parallel {
                        thread {
                            actor(LockFreeCowListTest::remove, 1)
                            actor(LockFreeCowListTest::addFirst, 2)
                        }
                        thread {
                            actor(LockFreeCowListTest::clear)
                            actor(LockFreeCowListTest::indexOf, 2)
                        }
                    }
                    post { actor(LockFreeCowListTest::snapshot) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
