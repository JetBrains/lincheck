// Fakes for testing org.jkiss.dbeaver.model.net.ssh.AbstractSessionController (DBeaver, net.ssh plugin) at the class
// level, without SSH. They live in the controller's package so that the tests can follow a DirectSession to the
// underlying session (protected members are package-visible in Java).
package org.jkiss.dbeaver.model.net.ssh

import org.eclipse.core.runtime.IProgressMonitor
import org.jkiss.dbeaver.DBException
import org.jkiss.dbeaver.model.DBPDataSourceContainer
import org.jkiss.dbeaver.model.net.ssh.config.SSHAuthConfiguration
import org.jkiss.dbeaver.model.net.ssh.config.SSHHostConfiguration
import org.jkiss.dbeaver.model.net.ssh.config.SSHPortForwardConfiguration
import org.jkiss.dbeaver.model.runtime.DBRBlockingObject
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor
import org.jkiss.dbeaver.model.net.DBWHandlerConfiguration
import java.io.InputStream
import java.io.OutputStream

/**
 * Local ports are a machine-wide resource: a port bound by one SSH session cannot be bound by another one.
 * JSch fails the same way ("PortForwardingL: local port ... cannot be bound" / "... is not registered").
 */
class PortTable {
    private val owners = HashMap<Int, FakeSsh>()

    @Synchronized fun bind(port: Int, session: FakeSsh) {
        if (owners.containsKey(port)) throw DBException("local port $port cannot be bound")
        owners[port] = session
    }

    @Synchronized fun unbind(port: Int, session: FakeSsh) {
        if (owners[port] !== session) throw DBException("local port $port is not registered")
        owners.remove(port)
    }

    @Synchronized fun releaseAll(session: FakeSsh) {
        val it = owners.values.iterator()
        while (it.hasNext()) if (it.next() === session) it.remove()
    }

    @Synchronized fun owner(port: Int): FakeSsh? = owners[port]
}

/**
 * The underlying SSH connection, modelled on JSCHSession: connect opens a new connection (so a session can be
 * reconnected), disconnect drops it with all its port forwards, removePortForward on a closed session is a no-op.
 */
class FakeSsh(private val ports: PortTable, val id: Int) : AbstractSession() {
    private var connected = false

    @Synchronized fun isUp(): Boolean = connected

    @Synchronized override fun connect(
        monitor: DBRProgressMonitor, destination: SSHHostConfiguration, configuration: DBWHandlerConfiguration
    ) {
        connected = true
    }

    @Synchronized override fun disconnect(monitor: DBRProgressMonitor, configuration: DBWHandlerConfiguration, timeout: Long) {
        connected = false
        ports.releaseAll(this)
    }

    @Synchronized override fun setupPortForward(configuration: SSHPortForwardConfiguration): SSHPortForwardConfiguration {
        if (!connected) throw DBException("session is not connected")
        ports.bind(configuration.localPort(), this)
        return configuration
    }

    @Synchronized override fun removePortForward(configuration: SSHPortForwardConfiguration) {
        if (!connected) return
        ports.unbind(configuration.localPort(), this)
    }

    override fun getFile(src: String, dst: OutputStream, monitor: DBRProgressMonitor) = throw UnsupportedOperationException()
    override fun putFile(src: InputStream, dst: String, monitor: DBRProgressMonitor) = throw UnsupportedOperationException()
    override fun getClientVersion(): String = "fake"
    override fun getServerVersion(): String = "fake"
    override fun toString(): String = "ssh#$id"
}

/** The controller under test; only the session factory is supplied, as JSCHSessionController does. */
class FakeController : AbstractSessionController<FakeSsh>() {
    val ports = PortTable()
    private val created = ArrayList<FakeSsh>()

    override fun createSession(): FakeSsh = synchronized(created) {
        val s = FakeSsh(ports, created.size + 1)
        created.add(s)
        s
    }

    /** Underlying sessions that are connected now. */
    fun connected(): List<FakeSsh> = synchronized(created) {
        val result = ArrayList<FakeSsh>()
        for (s in created) if (s.isUp()) result.add(s)
        result
    }
}

/** A data source: the controller only uses it as a map key. */
class Container(private val name: String) : DBPDataSourceContainer {
    override fun toString(): String = name
}

class NoMonitor : DBRProgressMonitor {
    override fun getNestedMonitor(): IProgressMonitor = throw UnsupportedOperationException()
    override fun beginTask(name: String, totalWork: Int) {}
    override fun done() {}
    override fun subTask(name: String) {}
    override fun worked(work: Int) {}
    override fun isCanceled(): Boolean = false
    override fun startBlock(`object`: DBRBlockingObject, taskName: String?) {}
    override fun endBlock() {}
    override fun getActiveBlocks(): List<DBRBlockingObject>? = null
}

/**
 * Two data sources X and Y whose SSH tunnels have the same settings: the same SSH host and user, and the same
 * forward of the fixed local port 5433 to db.internal:5432 ("share tunnels" is on by default). Each data source
 * connects and disconnects in its own thread, one tunnel at a time, as SSHTunnelImpl does.
 */
open class TwoDataSources {
    protected val controller = FakeController()
    private val host = SSHHostConfiguration("dbeaver", "bastion.example", 22, SSHAuthConfiguration.Agent(null))
    private val forward = SSHPortForwardConfiguration("127.0.0.1", 5433, "db.internal", 5432)
    private val cfgX = DBWHandlerConfiguration(Container("X"))
    private val cfgY = DBWHandlerConfiguration(Container("Y"))
    private val monitor = NoMonitor()
    protected var sessionX: SSHSession? = null
    protected var sessionY: SSHSession? = null

    protected fun doOpenX(): String {
        if (sessionX != null) return "already open"
        return try {
            sessionX = controller.acquireSession(monitor, cfgX, host, null, forward); "open"
        } catch (e: DBException) {
            "error: ${e.message}"
        }
    }

    protected fun doOpenY(): String {
        if (sessionY != null) return "already open"
        return try {
            sessionY = controller.acquireSession(monitor, cfgY, host, null, forward); "open"
        } catch (e: DBException) {
            "error: ${e.message}"
        }
    }

    protected fun doCloseX(): String {
        val s = sessionX ?: return "not open"
        sessionX = null
        return try {
            controller.release(monitor, s, cfgX, 0); "closed"
        } catch (e: DBException) {
            "error: ${e.message}"
        }
    }

    protected fun doCloseY(): String {
        val s = sessionY ?: return "not open"
        sessionY = null
        return try {
            controller.release(monitor, s, cfgY, 0); "closed"
        } catch (e: DBException) {
            "error: ${e.message}"
        }
    }

    /** The SSH connection behind a session returned by acquireSession (a DirectSession over a ShareableSession). */
    protected fun underlying(s: SSHSession): FakeSsh =
        ((s as AbstractSessionController.DirectSession<*>).inner.session) as FakeSsh

    /** Whether the tunnel of a data source works: its SSH connection is up and owns local port 5433. */
    protected fun tunnel(name: String, s: SSHSession?): String {
        if (s == null) return "$name: no tunnel"
        val ssh = underlying(s)
        val owner = controller.ports.owner(5433)
        return if (ssh.isUp() && owner === ssh) "$name: tunnel works" else "$name: ${ssh} up=${ssh.isUp()}, port 5433 owner=$owner"
    }

    companion object {
        init {
            // Initialise utility classes and the records' ObjectMethods call sites before the checker starts.
            val h = SSHHostConfiguration("u", "h", 22, SSHAuthConfiguration.Agent(null))
            val f = SSHPortForwardConfiguration("127.0.0.1", 1, "r", 2)
            check(h.hashCode() == SSHHostConfiguration("u", "h", 22, SSHAuthConfiguration.Agent(null)).hashCode())
            check(f == SSHPortForwardConfiguration("127.0.0.1", 1, "r", 2) && h.toString().isNotEmpty() && f.toString().isNotEmpty())
            check(DBWHandlerConfiguration(null).getBooleanProperty(SSHConstants.PROP_SHARE_TUNNELS, true))
        }
    }
}
