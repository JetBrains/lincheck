// Verifier's check of F1 and F2 without Lincheck: the same two read operations as FindingReadConverterCrossTalkTest
// and FindingReadConverterLostPutTest, run by two real threads that start each trial together (spin barrier).
// No Lincheck code runs in this method, so the hash codes are the JVM's real ones (no tool gap G1).
//   F1: both readers register a converter for (Integer, STRING); a trial is bad when one reader's holder then holds
//       the other reader's converter (both return the same tag).
//   F2: the readers register converters for two types whose keys share a bucket of the 64-slot shared table; a trial
//       is bad when one of the two keys is missing from the shared map after both constructors returned.
// The method fails (status FAIL) when either bad outcome is seen; the counts are printed as REALTHREADS lines.
import com.alibaba.excel.context.xlsx.DefaultXlsxReadContext
import com.alibaba.excel.converters.ConverterKeyBuild
import com.alibaba.excel.converters.DefaultConverterLoader
import com.alibaba.excel.enums.CellDataTypeEnum
import com.alibaba.excel.support.ExcelTypeEnum
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class FindingReadConverterRealThreadsTest {

    /** Two worker threads that run [a] and [b] once per trial, both released by one write of [phase]. */
    private class Racer(private val a: () -> String, private val b: () -> String) {
        private val phase = AtomicInteger(0)
        private val done = AtomicInteger(0)
        @Volatile var resultA: String = ""
        @Volatile var resultB: String = ""

        private fun worker(task: () -> String, store: (String) -> Unit) = Thread {
            var seen = 0
            while (true) {
                var p = phase.get()
                while (p == seen) { Thread.onSpinWait(); p = phase.get() }
                if (p < 0) break
                seen = p
                store(task())
                done.incrementAndGet()
            }
        }

        private val threads = listOf(worker(a) { resultA = it }, worker(b) { resultB = it })

        init { threads.forEach { it.isDaemon = true; it.start() } }

        fun trial(n: Int) {
            done.set(0)
            phase.set(n)
            while (done.get() < 2) Thread.onSpinWait()
        }

        fun stop() { phase.set(-1); threads.forEach { it.join() } }
    }

    private fun read(tag: String, type: Class<*>): String {
        val context = DefaultXlsxReadContext(
            readWorkbookWith(TagConverter(tag, type, CellDataTypeEnum.STRING)), ExcelTypeEnum.XLSX)
        return tagOf(context.readWorkbookHolder().converterMap(), ConverterKeyBuild.buildKey(type, CellDataTypeEnum.STRING))
    }

    private fun bucket(type: Class<*>): Int {
        val h = ConverterKeyBuild.buildKey(type, CellDataTypeEnum.STRING).hashCode()
        return (h xor (h ushr 16)) and 63
    }

    @Test
    fun realThreads() {
        warmUp()
        val map = DefaultConverterLoader.loadDefaultReadConverter()

        // F1: same key.
        val intType: Class<*> = Int::class.javaObjectType
        val intKey = ConverterKeyBuild.buildKey(intType, CellDataTypeEnum.STRING)
        val original = map[intKey]
        val r1 = Racer({ read("A", intType) }, { read("B", intType) })
        var trials1 = 0
        var crossTalk = 0
        var deadline = System.nanoTime() + 15_000_000_000L
        while (trials1 < 200_000 && System.nanoTime() < deadline) {
            map[intKey] = original
            r1.trial(++trials1)
            if (r1.resultA == r1.resultB) crossTalk++
        }
        r1.stop()
        map[intKey] = original
        println("REALTHREADS experiment=F1-same-key trials=$trials1 crossTalk=$crossTalk")

        // F2: two new keys in one bucket.
        val candidates: Array<Class<*>> = arrayOf(
            Any::class.java, Number::class.java, CharSequence::class.java, StringBuilder::class.java,
            StringBuffer::class.java, Thread::class.java, Runnable::class.java, Exception::class.java,
            RuntimeException::class.java, Error::class.java, Throwable::class.java, Void::class.java,
            Class::class.java, ClassLoader::class.java, Math::class.java, System::class.java, Runtime::class.java,
            java.lang.Iterable::class.java, java.lang.Comparable::class.java, Cloneable::class.java,
            AutoCloseable::class.java, java.lang.Enum::class.java, Process::class.java, Character::class.java,
            java.util.UUID::class.java, java.util.Optional::class.java, java.util.Random::class.java,
            java.net.URI::class.java, java.util.Locale::class.java, java.util.Currency::class.java,
        )
        var typeA: Class<*> = candidates[0]
        var typeB: Class<*> = candidates[1]
        search@ for (i in candidates.indices) for (j in i + 1 until candidates.size) {
            if (bucket(candidates[i]) == bucket(candidates[j])) { typeA = candidates[i]; typeB = candidates[j]; break@search }
        }
        val keyA = ConverterKeyBuild.buildKey(typeA, CellDataTypeEnum.STRING)
        val keyB = ConverterKeyBuild.buildKey(typeB, CellDataTypeEnum.STRING)
        val sizeBefore = map.size
        val r2 = Racer({ read("A", typeA) }, { read("B", typeB) })
        var trials2 = 0
        var lostA = 0
        var lostB = 0
        deadline = System.nanoTime() + 60_000_000_000L
        // Each lost insert leaves HashMap.size one too high; stop after 5 so that the table (37 entries,
        // threshold 48) never resizes, which would move the two keys into different buckets.
        while (trials2 < 2_000_000 && lostA + lostB < 5 && System.nanoTime() < deadline) {
            map.remove(keyA)
            map.remove(keyB)
            r2.trial(++trials2)
            if (!map.containsKey(keyA)) lostA++
            if (!map.containsKey(keyB)) lostB++
        }
        r2.stop()
        map.remove(keyA)
        map.remove(keyB)
        var entriesAfter = 0
        for (e in map.entries) entriesAfter++
        println("REALTHREADS experiment=F2-lost-insert types=${typeA.name},${typeB.name} " +
            "buckets=${bucket(typeA)},${bucket(typeB)} trials=$trials2 lostA=$lostA lostB=$lostB " +
            "mapSizeBefore=$sizeBefore mapSizeAfter=${map.size} entriesAfter=$entriesAfter")

        if (crossTalk > 0 || lostA + lostB > 0) {
            throw AssertionError("reproduced with real threads: F1 crossTalk=$crossTalk/$trials1, " +
                "F2 lost=${lostA + lostB}/$trials2")
        }
    }
}
