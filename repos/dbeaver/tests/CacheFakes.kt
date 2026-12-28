// Fakes for org.jkiss.dbeaver.model.struct.cache.AbstractObjectCache (DBeaver model plugin): metadata objects
// identified by a name, and a cache that exposes mergeCache the way JDBCObjectCache.loadObjects uses it.
import org.jkiss.dbeaver.model.DBPDataSource
import org.jkiss.dbeaver.model.struct.DBSObject
import org.jkiss.dbeaver.model.struct.cache.SimpleObjectCache
import org.jkiss.utils.CommonUtils

/** A metadata object (a table, say): a name and a version number that tells two instances apart. */
class Obj(private val name: String, private val version: Int) : DBSObject {
    override fun getName(): String = name
    override fun getDescription(): String? = null
    override fun isPersisted(): Boolean = true
    override fun getParentObject(): DBSObject? = null
    override fun getDataSource(): DBPDataSource? = null
    override fun toString(): String = "$name=$version"
}

/**
 * SimpleObjectCache with mergeCache made callable: JDBCObjectCache.loadObjects (synchronized on the cache, not on
 * its cacheSync) reads the objects from the database and passes them to mergeCache.
 */
class MergingCache : SimpleObjectCache<DBSObject, Obj>() {
    fun merge(objects: List<Obj>) = mergeCache(objects)
}

/** What a caller of getAllObjects/getCachedObjects does with the result: iterate it (here without any lock). */
fun describe(objects: List<Obj>): String {
    val sb = StringBuilder()
    val it = objects.iterator()
    while (it.hasNext()) {
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(it.next().toString())
    }
    return sb.toString()
}

object CacheWarmup {
    init {
        check(CommonUtils.isEmpty(ArrayList<Any>()))
    }
    fun touch() {}
}
