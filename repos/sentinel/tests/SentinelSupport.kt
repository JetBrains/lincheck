// alibaba/Sentinel 1.8.10 — shared test support.
import com.alibaba.csp.sentinel.log.LogTarget
import com.alibaba.csp.sentinel.log.Logger

/**
 * A RecordLog back end that does nothing.
 *
 * Sentinel looks its loggers up through its own SPI (LoggerSpiProvider, java.util.ServiceLoader); this class is
 * registered in out/classes/META-INF/services/com.alibaba.csp.sentinel.log.Logger (source copy:
 * tests/resources/META-INF/services/). Without it RecordLog.info(..), which DynamicSentinelProperty.updateValue
 * and SentinelConfig call, would go to java.util.logging file handlers under ${user.home}/logs/csp:
 * file I/O inside the checked code and files outside the repository directory.
 */
@LogTarget("sentinelRecordLogger")
class NoopSentinelLogger : Logger {
    override fun info(format: String?, vararg arguments: Any?) {}
    override fun info(msg: String?, e: Throwable?) {}
    override fun warn(format: String?, vararg arguments: Any?) {}
    override fun warn(msg: String?, e: Throwable?) {}
    override fun trace(format: String?, vararg arguments: Any?) {}
    override fun trace(msg: String?, e: Throwable?) {}
    override fun debug(format: String?, vararg arguments: Any?) {}
    override fun debug(msg: String?, e: Throwable?) {}
    override fun error(format: String?, vararg arguments: Any?) {}
    override fun error(msg: String?, e: Throwable?) {}
}
