// Helpers shared by the logback tests.
import ch.qos.logback.core.Appender
import ch.qos.logback.core.Context
import ch.qos.logback.core.filter.Filter
import ch.qos.logback.core.spi.FilterReply
import ch.qos.logback.core.status.Status

/**
 * A minimal appender: no context, no filters, no locks, always started.
 * [append] is its only behaviour, so the checker explores the code of the class under test, not of AppenderBase.
 */
abstract class BareAppender<E>(private val appenderName: String) : Appender<E> {
    protected abstract fun append(event: E)
    override fun doAppend(event: E) = append(event)
    override fun getName(): String = appenderName
    override fun setName(name: String?) {}
    override fun start() {}
    override fun stop() {}
    override fun isStarted(): Boolean = true
    override fun setContext(context: Context?) {}
    override fun getContext(): Context? = null
    override fun addStatus(status: Status?) {}
    override fun addInfo(msg: String?) {}
    override fun addInfo(msg: String?, ex: Throwable?) {}
    override fun addWarn(msg: String?) {}
    override fun addWarn(msg: String?, ex: Throwable?) {}
    override fun addError(msg: String?) {}
    override fun addError(msg: String?, ex: Throwable?) {}
    override fun addFilter(newFilter: Filter<E>?) {}
    override fun clearAllFilters() {}
    override fun getCopyOfAttachedFiltersList(): MutableList<Filter<E>> = ArrayList()
    override fun getFilterChainDecision(event: E): FilterReply = FilterReply.NEUTRAL
}

/** An event that records which appenders saw it, one bit per appender. */
class BitEvent { var seen = 0 }

/** Sets its bit in every event it receives. */
class BitAppender(name: String, private val bit: Int) : BareAppender<BitEvent>(name) {
    override fun append(event: BitEvent) { event.seen = event.seen or bit }
}
