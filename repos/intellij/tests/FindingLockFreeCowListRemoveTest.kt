// JetBrains/intellij-community c181c0d2 — com.intellij.util.containers.LockFreeCopyOnWriteArrayList:
// remove(Object) removes the LAST occurrence of the element, although its Javadoc (and List.remove(Object))
// say "Removes the first occurrence ... removes the element with the lowest index".
// Sequential: the list is checked against java.util.ArrayList as the specification of the List contract.
package com.intellij.util.containers

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** The List contract, as implemented by java.util.ArrayList. */
class ArrayListSpecification {
    private val list = java.util.ArrayList<Int>()

    fun add(v: Int): Boolean = list.add(v)
    fun remove(v: Int): Boolean = list.remove(v)   // List.remove(Object)
    fun snapshot(): String = list.toString()
}

class FindingLockFreeCowListRemoveTest {
    private val list = LockFreeCopyOnWriteArrayList<Int>()

    @Operation fun add(v: Int): Boolean = list.add(v)
    @Operation fun remove(v: Int): Boolean = list.remove(v)   // List.remove(Object)
    @Operation fun snapshot(): String = list.toString()

    // [1, 2, 1]; one thread removes the element 1, the other only looks; the content is read afterwards.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial {
                    actor(FindingLockFreeCowListRemoveTest::add, 1)
                    actor(FindingLockFreeCowListRemoveTest::add, 2)
                    actor(FindingLockFreeCowListRemoveTest::add, 1)
                }
                parallel {
                    thread { actor(FindingLockFreeCowListRemoveTest::remove, 1) }
                    thread { actor(FindingLockFreeCowListRemoveTest::snapshot) }
                }
                post { actor(FindingLockFreeCowListRemoveTest::snapshot) }
            }
            sequentialSpecification = ArrayListSpecification::class.java
        }
    }

    /**
     * Plain sequential calls on the real class, without any checker, printed next to what
     * java.util.concurrent.CopyOnWriteArrayList does. Runs after the Lincheck run of each method.
     */
    private fun sequentialProbe() {
        val idea = LockFreeCopyOnWriteArrayList<Int>()
        val jdk = java.util.concurrent.CopyOnWriteArrayList<Int>()
        println("SEQ-PROBE addAll(emptyList()) on an empty list returns: " +
                "LockFreeCopyOnWriteArrayList=${idea.addAll(emptyList())}, CopyOnWriteArrayList=${jdk.addAll(emptyList())}")
        println("SEQ-PROBE remove(int 0) on an empty list throws: " +
                "LockFreeCopyOnWriteArrayList=${thrown { idea.removeAt(0) }}, CopyOnWriteArrayList=${thrown { jdk.removeAt(0) }}")
        for (v in intArrayOf(1, 2, 1)) {
            idea.add(v)
            jdk.add(v)
        }
        val ideaRemoved = idea.remove(1)
        val jdkRemoved = jdk.remove(1)
        println("SEQ-PROBE [1, 2, 1].remove(Object 1): " +
                "LockFreeCopyOnWriteArrayList=$ideaRemoved -> $idea, CopyOnWriteArrayList=$jdkRemoved -> $jdk")
    }

    private fun thrown(block: () -> Any?): String =
        try {
            block()
            "no exception"
        }
        catch (e: Throwable) {
            e.javaClass.name
        }

    @Test fun classic() = try { Lincheck.runConcurrentTest(options(), this::class.java) } finally { sequentialProbe() }
    @Test fun sc() = try { options().model(Model.SC).checkOrFail(this::class.java) } finally { sequentialProbe() }
    @Test fun jmm() = try { options().model(Model.JMM).checkOrFail(this::class.java) } finally { sequentialProbe() }
}
