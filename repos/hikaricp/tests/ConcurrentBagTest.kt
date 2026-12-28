// HikariCP 7.1.0 — ConcurrentBag with the pool's own entry class (PoolEntry, package-private).
//
// Contract (ConcurrentBag Javadoc): borrow — "a borrowed instance from the bag or null if a timeout occurs";
// requite — "This method will return a borrowed object to the bag"; remove — "This method should only be
// called with objects obtained by borrow(long, TimeUnit) or reserve(T)"; reserve — "true if the item was able
// to be reserved, false otherwise"; unreserve — "make an item reserved via reserve(T) available again for
// borrowing". So an entry has one owner at a time, and only its owner requites, unreserves or removes it:
// every scenario gives each thread its own "holder" slot h, and the test never touches an entry it does not hold.
//
// Which entry a borrow returns depends on the borrowing thread's ThreadLocal list and is not specified,
// so results are success flags and state counts, never entry identities. getCount(state) is used only in the
// final, quiescent part of a scenario.
//
// Scenarios 1-6, the non-blocking protocol: borrow with a zero timeout, where the SynchronousQueue hand-off can
// never succeed (both sides are non-waiting). With two threads a failed borrow is then always explained by a
// moment at which no entry was available, because requite/unreserve/add spin until concurrent borrowers left.
//
// Scenarios 7-9, the waiting borrow and the hand-off: borrow(timeout) registers itself in `waiters`
// (ConcurrentBag.java:175), scans the shared list (:177) and then waits in handoffQueue.poll(timeout) (:192);
// add (:251-256), requite (:218-231) and unreserve (:350-363) publish the entry first and then look at `waiters`
// and offer the entry to the hand-off queue until a waiter has taken it or none is left: "publish, then look at
// the other side's flag" on both sides, so a waiter must never stay parked while an entry is available.
// The checker's clock does not advance (System.nanoTime() is a constant there), so the 1 ms timeout never
// expires under the checker and a lost wake-up shows up as a deadlock. In the sequential specification (the same
// class on a plain JVM) a waiting borrow on an empty bag returns false after 1 ms, which is one of the two
// sequential outcomes of each of these scenarios; each of them guarantees an entry for the waiting borrower.
//
// Every access involved is volatile or atomic (AtomicInteger waiters, the volatile array of
// CopyOnWriteArrayList, PoolEntry's volatile state through an AtomicIntegerFieldUpdater, SynchronousQueue),
// so sc and jmm are not expected to differ.
//
// enter() is not part of the bag's protocol. The event-structure checker resolves the fields of the test
// instance to the objects of its first invocation, so the bag's ThreadLocal would still hold the lists that the
// test threads filled in earlier invocations (see RESULT.md, "Tool gaps"). enter() is the first actor of every
// thread and removes the calling thread's list; on a fresh bag (classic checker, sequential specification) it
// does nothing. It runs outside the analysis (addGuarantee(...).ignore()).
package com.zaxxer.hikari.pool

import com.zaxxer.hikari.util.ConcurrentBag
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Removes the calling thread's value of a bag's private ThreadLocal `threadLocalList` (ConcurrentBag.java:72). */
object BagThreadLocals {
    private val threadLocalList =
        ConcurrentBag::class.java.getDeclaredField("threadLocalList").also { it.setAccessible(true) }

    fun forget(bag: ConcurrentBag<*>) {
        (threadLocalList.get(bag) as ThreadLocal<*>).remove()
    }
}

class ConcurrentBagTest {
    private val bag = ConcurrentBag<PoolEntry>(ConcurrentBag.IBagStateListener { _ -> })
    private val entries = Array(2) { PoolEntry(null, null, false, true) }   // not in the bag until add(i)
    private val held = arrayOfNulls<PoolEntry>(4)                            // held[h]: what holder h owns

    private fun take(h: Int): PoolEntry? {
        val e = held[h]
        held[h] = null
        return e
    }

    /** First actor of every thread, see the note at the top of the file. */
    @Operation fun enter() = BagThreadLocals.forget(bag)

    @Operation fun add(i: Int) = bag.add(entries[i])

    @Operation fun borrow(h: Int): Boolean {
        val e = bag.borrow(0L, TimeUnit.MILLISECONDS) ?: return false
        held[h] = e
        return true
    }

    /** A borrow that waits for an entry to be handed over. */
    @Operation fun borrowWaiting(h: Int): Boolean {
        val e = bag.borrow(1L, TimeUnit.MILLISECONDS) ?: return false
        held[h] = e
        return true
    }

    @Operation fun requite(h: Int): Boolean {
        val e = take(h) ?: return false
        bag.requite(e)
        return true
    }

    @Operation fun reserve(i: Int, h: Int): Boolean {
        val e = entries[i]
        if (!bag.reserve(e)) return false
        held[h] = e
        return true
    }

    @Operation fun unreserve(h: Int): Boolean {
        val e = take(h) ?: return false
        bag.unreserve(e)
        return true
    }

    @Operation fun remove(h: Int): Boolean {
        val e = take(h) ?: return false
        return bag.remove(e)
    }

    /** Final part only: how many entries are available / borrowed / reserved, and how many the bag holds. */
    @Operation fun counts(): String =
        "free=" + bag.getCount(ConcurrentBag.IConcurrentBagEntry.STATE_NOT_IN_USE) +
            " inUse=" + bag.getCount(ConcurrentBag.IConcurrentBagEntry.STATE_IN_USE) +
            " reserved=" + bag.getCount(ConcurrentBag.IConcurrentBagEntry.STATE_RESERVED) +
            " size=" + bag.size()

    private fun options() = LincheckSettings {
        modelChecking {
            addGuarantee(forClasses("com.zaxxer.hikari.pool.BagThreadLocals").allMethods().ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 600
        }
    }
        // 1. two borrowers of one entry, each returning what it got
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::add, 0) }
                    parallel {
                        thread { actor(ConcurrentBagTest::borrow, 0); actor(ConcurrentBagTest::requite, 0) }
                        thread {
                            actor(ConcurrentBagTest::enter)
                            actor(ConcurrentBagTest::borrow, 1)
                            actor(ConcurrentBagTest::requite, 1)
                        }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 2. the entry sits in thread 0's ThreadLocal list: thread 0 takes it from there, thread 1 from the shared list
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentBagTest::enter)
                        actor(ConcurrentBagTest::add, 0)
                        actor(ConcurrentBagTest::borrow, 0)
                        actor(ConcurrentBagTest::requite, 0)
                    }
                    parallel {
                        thread { actor(ConcurrentBagTest::borrow, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrow, 1) }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 3. keepalive pattern: reserve and unreserve against a borrower
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::add, 0) }
                    parallel {
                        thread { actor(ConcurrentBagTest::reserve, 0, 0); actor(ConcurrentBagTest::unreserve, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrow, 1) }
                    }
                    post { actor(ConcurrentBagTest::borrow, 2); actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 4. eviction pattern: reserve and remove against a borrower that has the entry in its ThreadLocal list
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentBagTest::enter)
                        actor(ConcurrentBagTest::add, 0)
                        actor(ConcurrentBagTest::borrow, 0)
                        actor(ConcurrentBagTest::requite, 0)
                    }
                    parallel {
                        thread { actor(ConcurrentBagTest::borrow, 0) }
                        thread {
                            actor(ConcurrentBagTest::enter)
                            actor(ConcurrentBagTest::reserve, 0, 1)
                            actor(ConcurrentBagTest::remove, 1)
                        }
                    }
                    post { actor(ConcurrentBagTest::borrow, 2); actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 5. a new entry is added while a borrower scans
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentBagTest::enter) }
                    parallel {
                        thread { actor(ConcurrentBagTest::add, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrow, 1) }
                    }
                    post { actor(ConcurrentBagTest::borrow, 2); actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 6. two entries: thread 0 returns one and borrows again while thread 1 borrows twice
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentBagTest::enter)
                        actor(ConcurrentBagTest::add, 0)
                        actor(ConcurrentBagTest::add, 1)
                        actor(ConcurrentBagTest::borrow, 0)
                    }
                    parallel {
                        thread { actor(ConcurrentBagTest::requite, 0); actor(ConcurrentBagTest::borrow, 0) }
                        thread {
                            actor(ConcurrentBagTest::enter)
                            actor(ConcurrentBagTest::borrow, 1)
                            actor(ConcurrentBagTest::borrow, 2)
                        }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 7. hand-off: a new entry is added while a borrower waits (or is about to wait)
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentBagTest::enter) }
                    parallel {
                        thread { actor(ConcurrentBagTest::add, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrowWaiting, 1) }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 8. hand-off: the only entry is returned while a borrower waits
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentBagTest::enter)
                        actor(ConcurrentBagTest::add, 0)
                        actor(ConcurrentBagTest::borrow, 0)
                    }
                    parallel {
                        thread { actor(ConcurrentBagTest::requite, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrowWaiting, 1) }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }
        // 9. hand-off: the only entry is unreserved while a borrower waits
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(ConcurrentBagTest::enter)
                        actor(ConcurrentBagTest::add, 0)
                        actor(ConcurrentBagTest::reserve, 0, 0)
                    }
                    parallel {
                        thread { actor(ConcurrentBagTest::unreserve, 0) }
                        thread { actor(ConcurrentBagTest::enter); actor(ConcurrentBagTest::borrowWaiting, 1) }
                    }
                    post { actor(ConcurrentBagTest::counts) }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Load and initialise every class the scenarios use before a checker runs them.
            val bag = ConcurrentBag<PoolEntry>(ConcurrentBag.IBagStateListener { _ -> })
            val e = PoolEntry(null, null, false, true)
            bag.add(e)
            bag.requite(bag.borrow(1L, TimeUnit.MILLISECONDS))
            bag.reserve(e)
            bag.unreserve(e)
            bag.borrow(0L, TimeUnit.MILLISECONDS)
            bag.borrow(1L, TimeUnit.MILLISECONDS)   // nothing left: waits 1 ms in the hand-off queue
            bag.remove(e)
            BagThreadLocals.forget(bag)
        }
    }
}
