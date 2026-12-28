// apollo-client 2.5.0 — PropertiesConfigFile keeps the previous release's content after a release (F1, stale cache),
// shown with real threads and without Lincheck (verifier's test).
//
// The interleaving is the one of the sc/jmm report of FindingPropertiesConfigFileStaleContentTest, whose classic run
// timed out. It is forced through two callbacks that the library calls from inside the racing methods and that the
// test owns, so no library code is changed:
// - the file's first Properties object holds a chosen thread at the start of Properties.store(Writer, String), which
//   PropertiesUtil.toString calls after PropertiesConfigFile.doGetContent() has read m_configProperties (line 65) and
//   before getContent() stores the rendered text in m_contentCache (line 54);
// - the repository's getSourceType(), which onRepositoryChange calls between update() (AbstractConfigFile.java:114)
//   and the second getContent() (line 117), can hold the changer thread there.
// A pause at either point is what a preemption of that thread does.
import com.ctrip.framework.apollo.ConfigFileChangeListener
import com.ctrip.framework.apollo.enums.ConfigSourceType
import com.ctrip.framework.apollo.internals.ConfigRepository
import com.ctrip.framework.apollo.internals.PropertiesConfigFile
import com.ctrip.framework.apollo.internals.RepositoryChangeListener
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.Writer
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Properties that hold [pausedThread] at the start of store(), outside the Properties monitor. */
class PausingProperties : Properties() {
    @Volatile var pausedThread: Thread? = null
    val paused = CountDownLatch(1)
    val resume = CountDownLatch(1)

    override fun store(writer: Writer?, comments: String?) {
        if (Thread.currentThread() === pausedThread) {
            paused.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
        }
        super.store(writer, comments)
    }
}

/** A fixed repository whose getSourceType() holds [gatedThread]. */
class GatedRepository(private val initial: Properties) : ConfigRepository {
    @Volatile var gatedThread: Thread? = null
    val atGate = CountDownLatch(1)
    val open = CountDownLatch(1)

    override fun getConfig(): Properties = initial
    override fun setUpstreamRepository(upstreamConfigRepository: ConfigRepository?) {}
    override fun addChangeListener(listener: RepositoryChangeListener?) {}
    override fun removeChangeListener(listener: RepositoryChangeListener?) {}
    override fun getSourceType(): ConfigSourceType {
        if (Thread.currentThread() === gatedThread) {
            atGate.countDown()
            check(open.await(10, TimeUnit.SECONDS))
        }
        return ConfigSourceType.REMOTE
    }
}

class FindingPropertiesConfigFileStaleRealThreadsTest {
    init { Warmup.ensure() }

    private fun show(s: String?): String = s?.replace("\n", "\\n") ?: "null"

    @Test fun realThreads() {
        // A. The application's first getContent() renders the old properties; the whole release k=2 runs before its
        //    store at line 54 (the sc/jmm trace).
        run {
            val old = PausingProperties().apply { setProperty("k", "1") }
            val file = PropertiesConfigFile("hunt", "application", GatedRepository(old))
            val events = LinkedBlockingQueue<String>()
            file.addChangeListener(ConfigFileChangeListener { e -> events.add("${show(e.oldValue)} -> ${show(e.newValue)}") })
            val readerResult = AtomicReference<String?>("unset")
            val reader = Thread { readerResult.set(file.content) }
            old.pausedThread = reader
            reader.start()
            check(old.paused.await(10, TimeUnit.SECONDS))
            file.onRepositoryChange("hunt", "application", props("k", "2"))   // the repository thread's release
            val duringPause = file.content
            old.resume.countDown()
            reader.join()
            val event = events.poll(10, TimeUnit.SECONDS)
            val later = listOf(file.content, file.content, file.content)
            val asProperties = file.asProperties().getProperty("k")
            file.onRepositoryChange("hunt", "application", props("k", "2"))   // same release again: ignored (line 106)
            val afterSameRelease = file.content
            file.onRepositoryChange("hunt", "application", props("k", "3"))   // next release
            val afterNextRelease = file.content
            println("A: content right after the release = ${show(duringPause)}; reader's getContent() = ${show(readerResult.get())}")
            println("A: change event = $event")
            println("A: later getContent() = ${later.map { show(it) }}; asProperties().k = $asProperties")
            println("A: after the same release again = ${show(afterSameRelease)}; after release k=3 = ${show(afterNextRelease)}")
            assertEquals("k=2\n", duringPause)
            assertEquals("k=1\n", readerResult.get())
            assertEquals("k=1\\n -> k=2\\n", event)
            assertEquals(listOf("k=1\n", "k=1\n", "k=1\n"), later)
            assertEquals("2", asProperties)
            assertEquals("k=1\n", afterSameRelease)
            assertEquals("k=3\n", afterNextRelease)
        }
        // B. The reader's store lands between update() and the second getContent() of the release: the change event
        //    reports the old text as the new one, and the cache keeps it.
        run {
            val old = PausingProperties().apply { setProperty("k", "1") }
            val repository = GatedRepository(old)
            val file = PropertiesConfigFile("hunt", "application", repository)
            val events = LinkedBlockingQueue<String>()
            file.addChangeListener(ConfigFileChangeListener { e -> events.add("${show(e.oldValue)} -> ${show(e.newValue)}") })
            val readerResult = AtomicReference<String?>("unset")
            val reader = Thread { readerResult.set(file.content) }
            old.pausedThread = reader
            reader.start()
            check(old.paused.await(10, TimeUnit.SECONDS))
            val changer = Thread { file.onRepositoryChange("hunt", "application", props("k", "2")) }
            repository.gatedThread = changer
            changer.start()
            check(repository.atGate.await(10, TimeUnit.SECONDS))   // changer is past update(), before line 117
            old.resume.countDown()
            reader.join()
            repository.open.countDown()
            changer.join()
            val event = events.poll(10, TimeUnit.SECONDS)
            val later = file.content
            val asProperties = file.asProperties().getProperty("k")
            println("B: reader's getContent() = ${show(readerResult.get())}; change event = $event")
            println("B: later getContent() = ${show(later)}; asProperties().k = $asProperties")
            assertEquals("k=1\n", readerResult.get())
            assertEquals("k=1\\n -> k=1\\n", event)
            assertEquals("k=1\n", later)
            assertEquals("2", asProperties)
        }
    }
}
