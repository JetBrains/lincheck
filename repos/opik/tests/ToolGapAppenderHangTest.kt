// Verifier's G1 checks on the real ClickHouseAppender with logback (the setup of ClickHouseAppenderTest), to tell a
// spinning lock acquisition from a slow one:
//   ToolGapAppenderLongTimeoutTest  the first scenario of ClickHouseAppenderTest, with an invocation timeout of 240 s
//                                   instead of 30 s: a spin is still reported as hung, a slow invocation completes;
//   ToolGapAppenderSmallTest        the same scenario with one append instead of two in thread 1: the state of the hang
//                                   (thread 1 done, thread 2's flush draining the queue while nobody holds takeLock) is
//                                   still reachable, with a smaller execution.
package com.comet.opik.infrastructure.log

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ToolGapAppenderLongTimeoutTest {
    init { AppenderSupport.ensure() }

    private val scheduler = ManualScheduler()
    private val dao = FakeUserLogTables()
    private val appender = AppenderSupport.appender(dao, scheduler)
    private val events = Array(8) { AppenderSupport.event("e$it") }
    private val next = AtomicInteger()

    @Operation fun append() = appender.doAppend(events[next.getAndIncrement()])
    @Operation fun runTasks() { scheduler.runTasks() }
    @Operation fun completeInsert() { dao.completeOne() }
    @Validate fun invariants() = AppenderSupport.check(appender, dao, scheduler, next.get())

    private fun options() = LincheckSettings {
        invocationTimeoutMs = 240_000
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapAppenderLongTimeoutTest::append)
                    actor(ToolGapAppenderLongTimeoutTest::runTasks)
                    actor(ToolGapAppenderLongTimeoutTest::append)
                    actor(ToolGapAppenderLongTimeoutTest::append)
                }
                parallel {
                    thread { actor(ToolGapAppenderLongTimeoutTest::append); actor(ToolGapAppenderLongTimeoutTest::append) }
                    thread { actor(ToolGapAppenderLongTimeoutTest::completeInsert); actor(ToolGapAppenderLongTimeoutTest::runTasks) }
                }
                post { actor(ToolGapAppenderLongTimeoutTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

class ToolGapAppenderSmallTest {
    init { AppenderSupport.ensure() }

    private val scheduler = ManualScheduler()
    private val dao = FakeUserLogTables()
    private val appender = AppenderSupport.appender(dao, scheduler)
    private val events = Array(8) { AppenderSupport.event("e$it") }
    private val next = AtomicInteger()

    @Operation fun append() = appender.doAppend(events[next.getAndIncrement()])
    @Operation fun runTasks() { scheduler.runTasks() }
    @Operation fun completeInsert() { dao.completeOne() }
    @Validate fun invariants() = AppenderSupport.check(appender, dao, scheduler, next.get())

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            minimizeFailedScenario = false
            addCustomScenario {
                initial {
                    actor(ToolGapAppenderSmallTest::append)
                    actor(ToolGapAppenderSmallTest::runTasks)
                    actor(ToolGapAppenderSmallTest::append)
                    actor(ToolGapAppenderSmallTest::append)
                }
                parallel {
                    thread { actor(ToolGapAppenderSmallTest::append) }
                    thread { actor(ToolGapAppenderSmallTest::completeInsert); actor(ToolGapAppenderSmallTest::runTasks) }
                }
                post { actor(ToolGapAppenderSmallTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
