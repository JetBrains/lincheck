// Hystrix 1.5.18 (hystrix-core) — the jsr166e copies com.netflix.hystrix.util.LongAdder and LongMaxUpdater.
// Their base class Striped64 attaches a new Cell to the table with a plain array store (Striped64.java:238),
// and add()/update()/sum()/max() read the table slots with plain array loads.
// The file is in the library's package because Striped64, its per-thread hash code and retryUpdate()
// are package-private.
package com.netflix.hystrix.util

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Gives the calling thread a fresh Striped64 hash code whose low bit is [slot], so that the thread uses
 * cell `slot` of the two-cell table (NCPU = 2 on this machine, the table never grows beyond two cells).
 *
 * The real hash code is a random int per thread (Striped64.HashCode), shared by all Striped64 instances and
 * re-randomised on every collision, so any value is a legal one at the start of an operation.
 * It is replaced at the start of every operation for a second reason: the holder object lives in a ThreadLocal
 * of the checker's worker thread and would otherwise survive from one explored execution into the next.
 */
internal fun pinThreadHash(slot: Int) {
    Striped64.threadHashCode.remove()
    Striped64.threadHashCode.get().code = slot + 2
}

/**
 * Runs the cell paths of both classes once on throw-away instances, in the constructor of the test class,
 * so that Striped64.Cell, Striped64.HashCode and friends are loaded and initialized before the checked
 * execution starts.
 */
internal fun warmUpStriped64() {
    pinThreadHash(0)
    val adder = LongAdder()
    adder.retryUpdate(1L, Striped64.threadHashCode.get(), true)
    adder.add(1L)
    adder.sum()
    val updater = LongMaxUpdater()
    updater.retryUpdate(1L, Striped64.threadHashCode.get(), true)
    updater.update(2L)
    updater.max()
    Striped64.threadHashCode.remove()
}

/**
 * LongMaxUpdater, public API only, three threads with a constant hash code each (thread 1 and 3: slot 1,
 * thread 2: slot 0). Suspicion: thread 1 and thread 2 collide on `base`, thread 2 creates the table,
 * thread 1 attaches a new Cell(-7) to slot 1 with a plain store, and thread 3 reads that slot without
 * synchronization, sees the cell, reads the default 0 of its volatile `value` and concludes that
 * the maximum is already at least -5.
 */
class LongMaxUpdaterCellPublicationTest {
    private val updater = LongMaxUpdater()

    init {
        warmUpStriped64()
    }

    @Operation
    fun update(x: Int, slot: Int) {
        pinThreadHash(slot)
        updater.update(x.toLong())
    }

    @Operation
    fun max(): Long = updater.max()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(LongMaxUpdaterCellPublicationTest::update, -20, 1)
                        actor(LongMaxUpdaterCellPublicationTest::update, -7, 1)
                    }
                    thread { actor(LongMaxUpdaterCellPublicationTest::update, -10, 0) }
                    thread { actor(LongMaxUpdaterCellPublicationTest::update, -5, 1) }
                }
                post { actor(LongMaxUpdaterCellPublicationTest::max) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * LongAdder, public API only, the same three-thread shape. Suspicion: thread 3 reads the freshly attached
 * Cell(4) through the racy slot read and its CAS on Cell.value succeeds against the default 0,
 * so that either 4 or 8 is lost from the final sum.
 */
class LongAdderCellPublicationTest {
    private val adder = LongAdder()

    init {
        warmUpStriped64()
    }

    @Operation
    fun add(x: Int, slot: Int) {
        pinThreadHash(slot)
        adder.add(x.toLong())
    }

    @Operation
    fun sum(): Long = adder.sum()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(LongAdderCellPublicationTest::add, 1, 1)
                        actor(LongAdderCellPublicationTest::add, 4, 1)
                    }
                    thread { actor(LongAdderCellPublicationTest::add, 2, 0) }
                    thread { actor(LongAdderCellPublicationTest::add, 8, 1) }
                }
                post { actor(LongAdderCellPublicationTest::sum) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * LongMaxUpdater, minimal scenario. The initial part brings the updater into its striped state — a table
 * with one cell in slot 0 — by calling retryUpdate() directly, which is exactly what update() does after
 * a failed CAS on `base` (LongMaxUpdater.java:72-79, Striped64.java:277-290).
 * Then two threads whose hash codes select the empty slot 1 update concurrently.
 */
class LongMaxUpdaterSeededCellTest {
    private val updater = LongMaxUpdater()

    init {
        warmUpStriped64()
    }

    @Operation
    fun seedCell(x: Int, slot: Int) {
        pinThreadHash(slot)
        updater.retryUpdate(x.toLong(), Striped64.threadHashCode.get(), true)
    }

    @Operation
    fun update(x: Int, slot: Int) {
        pinThreadHash(slot)
        updater.update(x.toLong())
    }

    @Operation
    fun max(): Long = updater.max()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(LongMaxUpdaterSeededCellTest::seedCell, -20, 0) }
                parallel {
                    thread { actor(LongMaxUpdaterSeededCellTest::update, -7, 1) }
                    thread { actor(LongMaxUpdaterSeededCellTest::update, -5, 1) }
                }
                post { actor(LongMaxUpdaterSeededCellTest::max) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** LongAdder, minimal scenario; the striped state is set up as in [LongMaxUpdaterSeededCellTest]. */
class LongAdderSeededCellTest {
    private val adder = LongAdder()

    init {
        warmUpStriped64()
    }

    @Operation
    fun seedCell(x: Int, slot: Int) {
        pinThreadHash(slot)
        adder.retryUpdate(x.toLong(), Striped64.threadHashCode.get(), true)
    }

    @Operation
    fun add(x: Int, slot: Int) {
        pinThreadHash(slot)
        adder.add(x.toLong())
    }

    @Operation
    fun sum(): Long = adder.sum()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(LongAdderSeededCellTest::seedCell, 1, 0) }
                parallel {
                    thread { actor(LongAdderSeededCellTest::add, 4, 1) }
                    thread { actor(LongAdderSeededCellTest::add, 8, 1) }
                }
                post { actor(LongAdderSeededCellTest::sum) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
