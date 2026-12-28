// JDK 17 — attempt to reproduce JDK-8392079 "ConcurrentSkipListMap.lowerKey() has non-linearizable outcomes"
// (fixed in mainline on 2026-09-22, not in 17u). NOT reproduced: the jmm run passed within its 30 000-execution cap,
// sc and classic were not run. The scenario is a hypothesis from reading the unfixed code:
// findNear() returns its predecessor node b when b.next is null (ConcurrentSkipListMap.java:1025-1027) without
// rechecking that b is still alive. Keys 1 and 2 are present; lowerKey(3) holds b = node(1); remove(1) nulls
// node(1).val but has not yet appended its marker; remove(2) then deletes node(2) and unlinks it from node(1);
// lowerKey(3) reads node(1).next == null and returns 1. The reader thread pins the order of the two removals:
// it sees key 1 absent and afterwards key 2 present, so key 1 was removed before key 2.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentSkipListMap

class FindingSkipListLowerKeyTest {
    private val map = ConcurrentSkipListMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun lowerKey(k: Int): Int? = map.lowerKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 30_000
            addCustomScenario {
                initial {
                    actor(FindingSkipListLowerKeyTest::put, 1, 1)
                    actor(FindingSkipListLowerKeyTest::put, 2, 2)
                }
                parallel {
                    thread { actor(FindingSkipListLowerKeyTest::lowerKey, 3) }
                    thread { actor(FindingSkipListLowerKeyTest::remove, 2) }
                    thread { actor(FindingSkipListLowerKeyTest::remove, 1) }
                    thread {
                        actor(FindingSkipListLowerKeyTest::get, 1)
                        actor(FindingSkipListLowerKeyTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
