// hutool 5.8.48 — helpers shared by the tests: a cron task that carries its id, the annotations used by the
// CacheableAnnotationAttribute tests, and a warm-up that loads, initialises and runs the tested classes once
// outside the explored executions.
import cn.hutool.core.annotation.CacheableAnnotationAttribute
import cn.hutool.core.lang.SimpleCache
import cn.hutool.core.lang.func.Func0
import cn.hutool.core.lang.mutable.Mutable
import cn.hutool.cron.CronException
import cn.hutool.cron.TaskTable
import cn.hutool.cron.task.Task
import cn.hutool.setting.GroupedMap
import java.util.concurrent.atomic.AtomicInteger

/** A cron task that only carries its id, so that a lookup's result can name the task it returned. */
class NamedTask(val name: String) : Task {
    override fun execute() {}
}

/** Adds the task named [id] under the id [id]; `false` when the id is taken (`CronException`). */
fun addTask(table: TaskTable, id: Int): Boolean {
    val name = id.toString()
    return try {
        table.add(name, null, NamedTask(name))
        true
    } catch (e: CronException) {
        false
    }
}

/** A runtime annotation whose single attribute has a default value. */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class Tag(val name: String = "dflt")

/** Carries `@Tag` without arguments: its `name()` is the default value. */
@Tag
class Tagged

/**
 * A hand-written annotation instance (no JDK proxy): `CacheableAnnotationAttribute.getValue()` invokes its
 * `name()` reflectively, like an annotation attribute.
 */
class FakeAnnotation : Annotation {
    fun name(): String = "dflt"
}

/**
 * The value factory of the SimpleCache tests: returns 1, 2, 3, ... so that every creation of a value shows in the
 * results. A named class rather than a lambda: the checker cannot read the fields of the hidden classes behind
 * `invokedynamic` lambdas (the first version warned "Failed to get object field offset for field arg$1").
 */
class CountingSupplier(private val counter: AtomicInteger) : Func0<Int> {
    override fun call(): Int = counter.incrementAndGet()
}

/** A `SimpleCache` over a plain `HashMap` (all its accesses are under the cache's read/write lock; no GC effects). */
fun newSimpleCache(): SimpleCache<Int, Int> = SimpleCache(HashMap<Mutable<Int>, Int>())

object HutoolWarmUp {
    init {
        val table = TaskTable()
        addTask(table, 2); addTask(table, 2); addTask(table, 3)
        table.getTask("3"); table.getTask("4"); table.remove("2"); table.remove("2")

        val fake = CacheableAnnotationAttribute(FakeAnnotation(), FakeAnnotation::class.java.getMethod("name"))
        fake.getValue(); fake.isValueEquivalentToDefaultValue()
        val real = CacheableAnnotationAttribute(
            Tagged::class.java.getAnnotation(Tag::class.java), Tag::class.java.getMethod("name"))
        real.getValue(); real.isValueEquivalentToDefaultValue()

        val grouped = GroupedMap()
        grouped.put("g", "2", "1"); grouped.size; grouped.get("g", "2"); grouped.remove("g", "2"); grouped.size

        val cache = newSimpleCache()
        cache.get(2, CountingSupplier(AtomicInteger())); cache.get(2); cache.remove(2); cache.get(3)
    }

    fun ensure() {}
}
