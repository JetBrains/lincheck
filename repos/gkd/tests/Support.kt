// gkd-kit/gkd @301e7e0a — shared helpers of the li.gkd.app.logging.FileLogWriter tests.
//
// FileLogWriter (gkd-app/src/commonMain/kotlin/li/gkd/app/logging/FileLogWriter.kt) is a bounded queue of log entries
// that callers fill with append() and one worker thread ("gkd-log-writer", started by the constructor, line 257)
// drains into files (drain(), lines 190-247): queue state under one monitor `lock`, wait()/notifyAll() handoff,
// low-level entries evicted or new entries dropped when the queue is full (lines 96-127), a loss summary written by
// the worker for every drop (lines 210-221).
//
// The programs run the real class on a real directory. Only the worker's end is arranged by the test, through the
// directory object (LogDirectory): close() joins the worker with a timeout and flush() waits with a timeout
// (lines 152-160, 179), and a timed Object.wait or Thread.join does not work under the checkers of this kit
// (ToolGapTimedWaitTest, RESULT.md).
import li.gkd.app.logging.FileLogWriter
import li.gkd.app.logging.LogLevel
import li.gkd.app.logging.LogLimits
import li.gkd.app.logging.LogMetadata
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.forClasses
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ends the worker thread: an Error passes drain()'s `catch (error: Exception)` (FileLogWriter.kt:224). */
class StopWorker : Error("stop worker") {
    override fun fillInStackTrace(): Throwable = this
}

/**
 * The real log directory with one hook. writeBatch() lists the directory after it has written and closed a batch
 * (managedFiles() at FileLogWriter.kt:324); its only other listing (line 282) runs before the first write, when the
 * directory holds no file yet. After [requestStop], the first post-write listing that finds the writer's queue empty
 * ends the worker thread with [StopWorker]: every entry appended before [requestStop] has then been written or
 * dropped.
 */
class LogDirectory(path: String) : File(path) {
    private val signal = java.lang.Object()
    @Volatile var writer: FileLogWriter? = null
    @Volatile private var stopRequested = false
    private var stopped = false

    fun requestStop() {
        stopRequested = true
    }

    fun awaitStopped() {
        synchronized(signal) { while (!stopped) signal.wait() }
    }

    override fun listFiles(): Array<File>? {
        val files = super.listFiles()
        if (stopRequested && files != null && files.isNotEmpty() && writer!!.status().queuedEntries == 0) {
            synchronized(signal) {
                stopped = true
                signal.notifyAll()
            }
            throw StopWorker()
        }
        return files
    }
}

/**
 * Settings that run JDK date formatting (FileLogWriter.formatTime, line 263) as ignored sections. It only touches
 * objects local to the calling thread and JDK caches that [warmUp] fills, so FileLogWriter's explored behaviour is the
 * same; it only made each execution slow (the first runs, out/logs/first-run/, timed out). File access stays as it
 * is: this Lincheck build fakes java.nio.file calls made in analysed code ("File operations are not supported in
 * Lincheck"), so the test reads and cleans the directory through java.io.File and kotlin.io only.
 */
fun ignoringJdkIo(): LincheckSettings = LincheckSettings {
    modelChecking { addGuarantee(forClasses { isJdkFormatting(it) }.allMethods().ignore()) }
}

private val IGNORED_CLASSES = setOf("java.util.Calendar", "java.util.GregorianCalendar", "java.util.TimeZone", "java.util.Date")

private fun isJdkFormatting(c: String) = c.startsWith("java.text.") || c.startsWith("sun.util.") || c in IGNORED_CLASSES

/** One append: [text] is a unique marker `<name>`, optionally padded to make the entry large. */
class Line(val level: LogLevel, val name: String, pad: Int = 0) {
    val text = "<$name>" + "x".repeat(pad)
}

/** What one execution left behind. */
data class Run(
    /** Marker names found in the log file, sorted (duplicates kept). */
    val written: List<String>,
    val dropped: Long,
    val queued: Int,
    /** The `total=` of every loss summary in the file, in file order. */
    val summaries: List<Long>,
    /** Problems found by [program]'s checks; empty when the execution is fine. */
    val problems: List<String>,
)

private val METADATA = LogMetadata("Hunt", "1", "lincheck", "gkd 301e7e0a")

/** Directory for the log files of one test method, under out/ of this repository (one JVM per method). */
fun logDirFor(name: String): String {
    val classes = File(Line::class.java.protectionDomain.codeSource.location.toURI())
    val dir = File(classes.parentFile, "logdir-$name")
    dir.mkdirs()
    return dir.path
}

private fun log(w: FileLogWriter, thread: String, line: Line) =
    w.append("t", thread, "l", listOf(line.text), 1000L, line.level)

/** The content of the log files in [path], in file-name order. */
fun readLog(path: String): String =
    (File(path).listFiles() ?: emptyArray()).filter { it.name.startsWith("gkd-") }.sortedBy { it.name }
        .joinToString("") { it.readText() }

/** Positions of `<name>` in [text]. */
private fun positions(text: String, name: String): List<Int> {
    val result = ArrayList<Int>()
    var i = text.indexOf("<$name>")
    while (i >= 0) {
        result.add(i)
        i = text.indexOf("<$name>", i + 1)
    }
    return result
}

/** The `total=` values of the loss summaries ("log_queue_dropped=N total=M", FileLogWriter.kt:218). */
private fun summaryTotals(text: String): List<Long> {
    val result = ArrayList<Long>()
    var i = text.indexOf(" total=")
    while (i >= 0) {
        var j = i + 7
        while (j < text.length && text[j].isDigit()) j++
        result.add(text.substring(i + 7, j).toLong())
        i = text.indexOf(" total=", j)
    }
    return result
}

/**
 * Two threads append [first] and [second] to a fresh writer over the emptied directory [path]; if [flushFirst],
 * the first thread calls flush() after its first append and checks that this entry is in the file when flush returns.
 * Then the main thread requests the stop, appends one more entry `<stop>` and waits until the worker has stopped.
 *
 * Checked: no marker is written twice; every entry is written, dropped (counted by status().dropped) or, for `<stop>`
 * only, still queued; each thread's entries are written in the order it appended them; the entries in [mustSurvive]
 * are written; loss-summary totals grow and never exceed the drops.
 */
fun program(
    path: String,
    limits: LogLimits,
    first: List<Line>,
    second: List<Line>,
    mustSurvive: Set<String>,
    flushFirst: Boolean = false,
): Run {
    File(path).listFiles()?.forEach { it.delete() }
    val dir = LogDirectory(path)
    val w = FileLogWriter(dir, METADATA, limits)
    dir.writer = w
    val flushProblem = arrayOfNulls<String>(1)
    val t1 = Thread {
        for ((i, line) in first.withIndex()) {
            log(w, "T1", line)
            if (flushFirst && i == 0) {
                flushProblem[0] =
                    try {
                        w.flush()
                        if (readLog(path).contains(line.text)) null else "flush returned before ${line.name} was written"
                    } catch (e: IOException) {
                        "flush threw $e"
                    }
            }
        }
    }
    val t2 = Thread { for (line in second) log(w, "T2", line) }
    t1.start(); t2.start()
    t1.join(); t2.join()
    dir.requestStop()
    val stop = Line(LogLevel.INFO, "stop")
    log(w, "main", stop)
    dir.awaitStopped()
    val status = w.status()
    val text = readLog(path)
    val all = first + second + stop

    val problems = mutableListOf<String>()
    flushProblem[0]?.let { problems += it }
    val at = all.associate { it.name to positions(text, it.name) }
    val inFile = all.map { it.name }.filter { at.getValue(it).isNotEmpty() }
    for ((name, found) in at) if (found.size > 1) problems += "$name written ${found.size} times"
    val written = at.values.sumOf { it.size }
    if (all.size.toLong() != written + status.dropped + status.queuedEntries)
        problems += "lost: ${all.size} appended, $written written, ${status.dropped} dropped, ${status.queuedEntries} queued"
    if (status.queuedEntries > 1 || (status.queuedEntries == 1 && "stop" in inFile))
        problems += "queued after the stop: ${status.queuedEntries}"
    for (thread in listOf(first, second)) {
        val starts = thread.mapNotNull { at.getValue(it.name).firstOrNull() }
        if (starts != starts.sorted()) problems += "order: ${thread.map { it.name }} written at $starts"
    }
    for (name in mustSurvive) if (name !in inFile) problems += "$name was dropped"
    val summaries = summaryTotals(text)
    if (summaries != summaries.sorted().distinct() || (summaries.lastOrNull() ?: 0L) > status.dropped)
        problems += "loss summaries $summaries for ${status.dropped} drops"
    return Run(inFile.sorted(), status.dropped, status.queuedEntries, summaries, problems)
}

/**
 * Runs once on real threads before a checker starts: loads and initialises every class the programs use
 * (date formats, file streams), so that no class initialiser runs inside an explored execution.
 * A JVM-wide handler keeps the intended end of the worker thread out of the log.
 */
fun warmUp(path: String) {
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        if (e !is StopWorker) {
            System.err.println("Uncaught in ${t.name}: $e")
            e.printStackTrace()
        }
    }
    for (pattern in listOf("yyyyMMdd", "HH:mm:ss.SSS", "yyyy-MM-dd HH:mm:ss.SSS"))
        SimpleDateFormat(pattern, Locale.ROOT).format(Date(1000L))
    for (r in listOf(
        program(path, slotsLimits(), slotsFirst(), slotsSecond(), setOf("e1")),
        program(path, bytesLimits(), bytesFirst(), bytesSecond(), setOf("e1")),
    )) check(r.problems.isEmpty()) { "warm-up on real threads: $r" }
}

// Program "slots": a queue of one entry; ERROR <e1> evicts any lower entry and is never dropped.
fun slotsLimits() = LogLimits(queueEntries = 1, queueBytes = 4096, entryBytes = 256, fileBytes = 65536, totalBytes = 65536)
fun slotsFirst() = listOf(Line(LogLevel.DEBUG, "d1"), Line(LogLevel.INFO, "i1"))
fun slotsSecond() = listOf(Line(LogLevel.ERROR, "e1"), Line(LogLevel.DEBUG, "d2"))

// Program "bytes": a byte budget of 256 for entries of 163-164 bytes; ERROR <e1> evicts <d1> and <i1> to fit.
fun bytesLimits() = LogLimits(queueEntries = 8, queueBytes = 256, entryBytes = 256, fileBytes = 65536, totalBytes = 65536)
fun bytesFirst() = listOf(Line(LogLevel.INFO, "i1", pad = 130), Line(LogLevel.DEBUG, "d1"))
fun bytesSecond() = listOf(Line(LogLevel.ERROR, "e1", pad = 130))
