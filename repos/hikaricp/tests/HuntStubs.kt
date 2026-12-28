// HikariCP 7.1.0 — stand-ins for what lies outside the library: the JDBC driver and the housekeeping scheduler.
// The library code under test is exactly the published jar.
//
// The stand-ins are ordinary classes whose instances reach the library through fields, and whose unneeded
// interface methods are forwarded to a stateless dynamic proxy. A first version kept the state in the
// invocation handlers of dynamic proxies; the event-structure checker failed on it with an internal error
// (see RESULT.md, "Tool gaps"), because objects captured by a handler never pass through a tracked read.
package hunt

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Statement
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/** Dynamic-proxy handler without any state: every method returns the default value of its return type. */
object Defaults : InvocationHandler {
    override fun invoke(proxy: Any?, method: Method, args: Array<out Any?>?): Any? {
        val type = method.returnType.name
        if (type == "boolean") return false
        if (type == "int") return 0
        if (type == "long") return 0L
        if (type == "java.lang.String") return "stand-in"
        return null
    }
}

inline fun <reified T : Any> defaults(): T =
    Proxy.newProxyInstance(Defaults::class.java.classLoader, arrayOf<Class<*>>(T::class.java), Defaults) as T

private val NO_STATEMENT: Statement = defaults<Statement>()
private val NO_CONNECTION: Connection = defaults<Connection>()
private val NO_DATA_SOURCE: DataSource = defaults<DataSource>()
private val NO_SCHEDULER: ScheduledExecutorService = defaults<ScheduledExecutorService>()
private val IDLE_FUTURE: ScheduledFuture<*> = defaults<ScheduledFuture<*>>()

/** A statement of the stand-in driver: it only remembers whether it has been closed. */
class RawStatement : Statement by NO_STATEMENT {
    @JvmField var closed = false

    override fun close() {
        closed = true
    }

    override fun isClosed(): Boolean = closed
}

/** One physical JDBC connection. It hands out up to four statements and knows which of them are still open. */
class RawConnection : Connection by NO_CONNECTION {
    private val statements = Array(4) { RawStatement() }
    private var created = 0

    override fun createStatement(): Statement = statements[created++]

    override fun isValid(timeout: Int): Boolean = true

    override fun toString(): String = "rawConnection"

    /** Statements that are still open on the physical connection. */
    fun openStatements(): Int {
        var open = 0
        for (i in 0 until created) if (!statements[i].closed) open++
        return open
    }
}

/** A DataSource that always returns the same physical connection. */
class RawDataSource(private val physical: Connection) : DataSource by NO_DATA_SOURCE {
    override fun getConnection(): Connection = physical

    override fun getConnection(username: String?, password: String?): Connection = physical
}

/** A scheduler that never runs anything and remembers the delay of the last task it was given. */
class RecordingScheduler : ScheduledExecutorService by NO_SCHEDULER {
    @JvmField var lastDelay = -1L

    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
        lastDelay = delay
        return IDLE_FUTURE
    }
}

/**
 * A started pool with exactly one pooled connection (created by the constructor's fail-fast check) and no
 * background activity: the housekeeper is given to a scheduler that never runs it, and maxLifetime, keepalive
 * and leak detection are off.
 */
fun newPool(raw: RawConnection): HikariDataSource {
    val config = HikariConfig()
    config.setPoolName("hunt")
    config.setDataSource(RawDataSource(raw))
    config.setMaximumPoolSize(1)
    config.setMinimumIdle(1)
    config.setMaxLifetime(0L)
    config.setKeepaliveTime(0L)
    config.setScheduledExecutor(NO_SCHEDULER)
    return HikariDataSource(config)
}
