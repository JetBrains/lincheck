// Verifier's G1 reduction, step 1: ClickHouseAppenderTest's first scenario on the real ClickHouseAppender (its Reactor
// insert pipeline, the fake DAO, the same @Validate), but without logback: append() calls the appender's append()
// directly through a test subclass, under one monitor as logback's synchronized AppenderBase.doAppend would.
// Question: does the sc/jmm hang at LinkedBlockingQueue.drainTo (takeLock.lock()) need logback?
package com.comet.opik.infrastructure.log

import ch.qos.logback.classic.spi.ILoggingEvent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class DirectAppender(dao: FakeUserLogTables, scheduler: ManualScheduler) :
    ClickHouseAppender(dao, AppenderSupport.config(), scheduler) {
    fun appendDirect(event: ILoggingEvent) = append(event)
}

class ToolGapAppenderNoLogbackTest {
    init { AppenderSupport.ensure() }

    private val scheduler = ManualScheduler()
    private val dao = FakeUserLogTables()
    private val appender = DirectAppender(dao, scheduler).apply { start() }
    private val monitor = Any()
    private val events = Array(8) { AppenderSupport.event("e$it") }
    private val next = AtomicInteger()

    @Operation fun append() = synchronized(monitor) { appender.appendDirect(events[next.getAndIncrement()]) }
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
                    actor(ToolGapAppenderNoLogbackTest::append)
                    actor(ToolGapAppenderNoLogbackTest::runTasks)
                    actor(ToolGapAppenderNoLogbackTest::append)
                    actor(ToolGapAppenderNoLogbackTest::append)
                }
                parallel {
                    thread { actor(ToolGapAppenderNoLogbackTest::append); actor(ToolGapAppenderNoLogbackTest::append) }
                    thread { actor(ToolGapAppenderNoLogbackTest::completeInsert); actor(ToolGapAppenderNoLogbackTest::runTasks) }
                }
                post { actor(ToolGapAppenderNoLogbackTest::runTasks) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
