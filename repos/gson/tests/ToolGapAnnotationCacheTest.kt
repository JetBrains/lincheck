// Verifier's minimal reproducer of the scout's G1 / F1 (no gson code). `Class.getAnnotation` reads a per-class cache,
// `Class.annotationData`: a `LinkedHashMap` keyed by the annotation's `Class` object (JDK 17 `Class.java:3940-3943`;
// rebuilt when missing or when `classRedefinedCount` changed, `Class.java:4051-4067`; filled by
// `AnnotationParser.parseAnnotations2`, `AnnotationParser.java:116-125`). A `Class` object does not override
// `hashCode()`, and in analysed code Lincheck replaces every such `hashCode()` call by 0
// (`Injections.hashCodeDeterministic` -> `identityHashCodeDeterministic`) -- but only in classes it has instrumented,
// and it instruments `java.util.HashMap` lazily, when analysed code first creates one. From then on, a cache built by
// the plain JVM (key stored under its real identity hash) is probed inside the run with hash 0 and misses, and a cache
// built inside the run (key stored under hash 0) is probed with the real hash by the code that runs outside the
// analysis -- the sequential specification Lincheck uses to check the results, and the plain JVM after the test -- and
// misses there. Lincheck's lazy retransformation of an annotated class inside the run raises its
// `classRedefinedCount`, so a cache built before the run is rebuilt inside it (gson's `Tagged`, `newThenRead` here).
//
// One thread: `useHashMap` (any analysed code that creates a HashMap; gson's `Gson.getAdapter` does at Gson.java:352),
// then the annotation of a class queried before the run (`readBefore`), of one first queried inside the run
// (`readInside`), and of one queried before the run and instantiated inside it before the query (`newThenRead`).
// Expected (plain JVM, sequential specification): 0, 1, 2, 3.
// `classic`/`sc`/`jmm` print the caches before and after the run (stored key hashes and `classRedefinedCount`, by
// reflection; run with `--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED`) and
// the plain JVM's answers after the run, then fail if the checker reported a failure.
// `diag` is the first diagnostic, without `useHashMap`: both of its runs pass (the scout's `ToolGapClassAnnotationTest`
// shape), and every cache keeps its real hashes, because java.util.HashMap is never instrumented there.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class CacheTag(val v: Int)

/** Its annotation cache is built by the plain JVM before the run. */
@CacheTag(1)
class ReadBefore

/** Its annotation cache is built inside the run. */
@CacheTag(2)
class ReadInside

/** Gson's `Tagged`: queried before the run, and an instance is created inside the run before the query. */
@CacheTag(3)
class NewThenRead

class ToolGapAnnotationCacheTest {
    /** 0. Creating a HashMap in analysed code makes Lincheck instrument java.util.HashMap, here. */
    @Operation fun useHashMap(): Int = HashMap<String, Int>().size

    /** 1, the value of ReadBefore's @CacheTag; -1 if getAnnotation returns null. */
    @Operation fun readBefore(): Int = ReadBefore::class.java.getAnnotation(CacheTag::class.java)?.v ?: -1

    /** 2, the value of ReadInside's @CacheTag; -1 if getAnnotation returns null. */
    @Operation fun readInside(): Int = ReadInside::class.java.getAnnotation(CacheTag::class.java)?.v ?: -1

    /** 3; the `new` makes Lincheck retransform NewThenRead inside the run, which makes its cache stale. */
    @Operation fun newThenRead(): Int = NewThenRead().javaClass.getAnnotation(CacheTag::class.java)?.v ?: -1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(ToolGapAnnotationCacheTest::useHashMap)
                        actor(ToolGapAnnotationCacheTest::readBefore)
                        actor(ToolGapAnnotationCacheTest::readInside)
                        actor(ToolGapAnnotationCacheTest::newThenRead)
                    }
                }
            }
        }
    }

    // Not a field: Lincheck instruments the classes of the objects a test instance refers to.
    private fun classes() = listOf(ReadBefore::class.java, ReadInside::class.java, NewThenRead::class.java)
    private fun states(label: String) =
        classes().forEach { println("TOOLGAP $label ${it.simpleName}: ${AnnotationCacheProbe.state(it)}") }

    private fun checkAndReport(name: String, settings: LincheckSettings) {
        println("TOOLGAP CacheTag.class: HashMap.hash=${AnnotationCacheProbe.spread(CacheTag::class.java)}")
        states("before the $name run")
        val failure = settings.failureOrNull(this::class.java)
        println("TOOLGAP $name: ${if (failure == null) "PASS" else "FAIL"}")
        failure?.let { println(it) }
        states("after the $name run")
        println("TOOLGAP plain JVM after the $name run: readBefore=${readBefore()} readInside=${readInside()} newThenRead=${newThenRead()}")
        if (failure != null) throw AssertionError("Lincheck found a failure, see the report above")
    }

    @Test fun classic() = checkAndReport("classic", options())
    @Test fun sc() = checkAndReport("sc", options().model(Model.SC))
    @Test fun jmm() = checkAndReport("jmm", options().model(Model.JMM))

    /** The first diagnostic run (log `out/verify-logs/ToolGapAnnotationCacheTest.diag.log`), kept as it ran. */
    private fun optionsWithoutHashMap() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread {
                        actor(ToolGapAnnotationCacheTest::readBefore)
                        actor(ToolGapAnnotationCacheTest::readInside)
                    }
                }
            }
        }
    }

    @Test fun diag() {
        fun states(label: String) = classes().forEach { println("DIAG $label ${it.simpleName}: ${AnnotationCacheProbe.state(it)}") }
        val tag = CacheTag::class.java
        println("DIAG CacheTag.class: identityHashCode=${System.identityHashCode(tag)} HashMap.hash=${AnnotationCacheProbe.spread(tag)}")
        NewThenRead::class.java.getAnnotation(tag)
        states("before")

        val a = optionsWithoutHashMap().failureOrNull(this::class.java)
        println("DIAG run A (readBefore; readInside), classic: ${a?.lines()?.take(12)?.joinToString("\n") ?: "PASS"}")
        states("after A, before any plain query")
        println("DIAG after A, plain JVM: readBefore=${readBefore()} readInside=${readInside()}")
        states("after A and the plain queries")

        val b = AnnotationCacheNewInstanceProbe.options().failureOrNull(AnnotationCacheNewInstanceProbe::class.java)
        println("DIAG run B (scout's shape: new NewThenRead(), then query), classic: ${b?.lines()?.take(14)?.joinToString("\n") ?: "PASS"}")
        states("after B, before any plain query")
        println("DIAG after B, plain JVM: newThenRead=${AnnotationCacheNewInstanceProbe().newThenRead()}")
        states("after B and the plain query")
    }

    companion object {
        init {
            check(ReadBefore::class.java.getAnnotation(CacheTag::class.java)?.v == 1)
            check(NewThenRead::class.java.getAnnotation(CacheTag::class.java)?.v == 3)
        }
    }
}

/** The shape of the scout's `ToolGapClassAnnotationTest`, for `ToolGapAnnotationCacheTest.diag`. */
class AnnotationCacheNewInstanceProbe {
    /** 3; creating the instance first makes Lincheck retransform NewThenRead inside the run. */
    @Operation fun newThenRead(): Int = NewThenRead().javaClass.getAnnotation(CacheTag::class.java)?.v ?: -1

    companion object {
        fun options() = LincheckSettings {
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 3
                minimizeFailedScenario = false
                addCustomScenario {
                    parallel { thread { actor(AnnotationCacheNewInstanceProbe::newThenRead) } }
                    post { actor(AnnotationCacheNewInstanceProbe::newThenRead) }
                }
            }
        }
    }
}

/** Reads `Class.annotationData` and `Class.classRedefinedCount` by reflection (needs the two `--add-opens`). */
object AnnotationCacheProbe {
    private fun field(owner: Class<*>, name: String) = owner.getDeclaredField(name).apply { isAccessible = true }
    private val nodeClass = Class.forName("java.util.HashMap\$Node")

    /** `HashMap.hash(key)` computed from the real identity hash code. */
    fun spread(key: Any): Int = System.identityHashCode(key).let { it xor (it ushr 16) }

    /** `classRedefinedCount`, the cache's `redefinedCount`, and every stored key with the hash it was stored under. */
    fun state(c: Class<*>): String = try { stateOrThrow(c) } catch (e: Exception) { "n/a ($e)" }

    private fun stateOrThrow(c: Class<*>): String {
        val count = field(Class::class.java, "classRedefinedCount").getInt(c)
        val data = field(Class::class.java, "annotationData").get(c) ?: return "classRedefinedCount=$count annotationData=null"
        val dataCount = field(data.javaClass, "redefinedCount").getInt(data)
        val map = field(data.javaClass, "annotations").get(data)
        val table = field(HashMap::class.java, "table").get(map) as Array<*>?
        val nodes = (table ?: arrayOfNulls<Any>(0)).withIndex().filter { it.value != null }.joinToString { (i, n) ->
            val key = field(nodeClass, "key").get(n) as Class<*>
            "[bucket $i] ${key.simpleName} storedHash=${field(nodeClass, "hash").getInt(n)} realHash=${spread(key)}"
        }
        return "classRedefinedCount=$count cache.redefinedCount=$dataCount (stale=${count != dataCount}) $nodes"
    }
}
