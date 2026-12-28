// glide 5.0.10 — DiskCacheWriteLocker: per-key ReentrantLocks in a HashMap, counted under the locker's monitor and
// recycled through a small pool (DiskCacheWriteLocker.java:20-104). release() returns a WriteLock to the pool (line 64)
// before it unlocks it (line 68), so the next acquire() of another key may take a lock that is still held.
// DiskLruCacheWrapper.put brackets each disk write with acquire/release (DiskLruCacheWrapper.java:111, 143).
// write(k) returns how many other threads were inside the critical section of key k: always 0.
package com.bumptech.glide.load.engine.cache

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:3")
class DiskCacheWriteLockerTest {
    private val locker = DiskCacheWriteLocker()
    private val inside = IntArray(4) // threads inside the critical section of each key, guarded by the key's lock

    @Operation fun write(@Param(name = "key") k: Int): Int {
        val key = "key$k"
        locker.acquire(key)
        try {
            val others = inside[k]
            inside[k] = others + 1
            inside[k] = inside[k] - 1
            return others
        } finally {
            locker.release(key)
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 600
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 0
            // Two keys in opposite orders: every release pools a WriteLock that the other thread's next acquire reuses.
            addCustomScenario {
                parallel {
                    thread { actor(DiskCacheWriteLockerTest::write, 2); actor(DiskCacheWriteLockerTest::write, 3) }
                    thread { actor(DiskCacheWriteLockerTest::write, 3); actor(DiskCacheWriteLockerTest::write, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
