// Halo 2.28.0-beta.3 — helpers of the index tests. The tests live in run.halo.app.extension.index because
// DefaultIndices, SingleValueIndex, MultiValueIndex, LabelIndex and the index specs are package-private.
package run.halo.app.extension.index

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import run.halo.app.extension.AbstractExtension
import run.halo.app.extension.Metadata
import java.time.Duration
import java.util.TreeSet
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReadWriteLock

/** A minimal extension: a name, one string field the tests index, and optional labels. */
class Doc(name: String, val key: String?, labels: Map<String, String>? = null) : AbstractExtension() {
    init {
        val m = Metadata()
        m.name = name
        if (labels != null) m.labels = labels
        metadata = m
    }
}

/** The labels `p=t`, in a fresh `java.util.HashMap` (the type Halo's JSON converter produces). */
fun publishedLabel(): Map<String, String> {
    val labels = java.util.HashMap<String, String>()
    labels["p"] = "t"
    return labels
}

/**
 * A single-value index on [Doc.key], built with the public builder plugins use (`IndexSpecs.single`).
 * (The helpers return public supertypes: Kotlin does not let a public function expose a package-private type.)
 */
fun keySpec(unique: Boolean): ValueIndexSpec<Doc, String> =
    IndexSpecs.single<Doc, String>("spec.key", String::class.java)
        .indexFunc { it.key }
        .unique(unique)
        .nullable(false)
        .build()

/** A multi-value index on [Doc.key] (a one-element set), built with `IndexSpecs.multi`. */
fun tagSpec(): ValueIndexSpec<Doc, String> =
    IndexSpecs.multi<Doc, String>("spec.tags", String::class.java)
        .indexFunc { d -> java.util.Set.of(d.key!!) }
        .unique(false)
        .nullable(true)
        .build()

@Suppress("UNCHECKED_CAST")
private fun asSingle(spec: ValueIndexSpec<Doc, String>) = spec as SingleValueIndexSpec<Doc, String>

@Suppress("UNCHECKED_CAST")
private fun asMulti(spec: ValueIndexSpec<Doc, String>) = spec as MultiValueIndexSpec<Doc, String>

/** `SingleValueIndex` over [keySpec]; the tests keep it in a private property and use its package-private API. */
fun newKeyIndex(unique: Boolean): Index<Doc, String> = SingleValueIndex(asSingle(keySpec(unique)))

/** `MultiValueIndex` over [tagSpec]. */
fun newTagIndex(): Index<Doc, String> = MultiValueIndex(asMulti(tagSpec()))

/**
 * `DefaultIndices` over the given indices, as `DefaultIndicesManager.add` builds it (DefaultIndicesManager.java:41-55).
 *
 * The per-name lock cache (DefaultIndices.java:28, 41-44) is replaced by one with the same bounds whose maintenance
 * runs on the calling thread and whose ticker is constant: the original runs Caffeine's maintenance on
 * `ForkJoinPool.commonPool()` and reads `System.nanoTime()`, neither of which a model checker can control. Each name
 * still gets its own `ReentrantReadWriteLock`, which is all `insert`/`update`/`delete` use.
 */
fun <E : run.halo.app.extension.Extension> testIndices(vararg indices: Index<E, *>): Indices<E> {
    val list = java.util.ArrayList<Index<E, *>>()
    for (i in indices) list.add(i)
    val result = DefaultIndices<E>(list)
    val field = DefaultIndices::class.java.getDeclaredField("lockCache")
    field.isAccessible = true
    field.set(
        result,
        Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofHours(1))
            .maximumSize(10_000)
            .executor(Executor { it.run() })
            .ticker(Ticker { 0L })
            .build<String, ReadWriteLock>()
    )
    return result
}

/** Sorted, comparable rendering of a set of primary keys. */
fun sorted(keys: Set<String>): String = TreeSet(keys).toString()

/**
 * Loads and links the classes the operations use once, outside the model checker. (Two `DefaultIndices`: indices
 * with the same name are dropped by its constructor, DefaultIndices.java:33-40.)
 */
fun warmUpIndices() {
    val single = newKeyIndex(false) as SingleValueIndex<Doc, String>
    val multi = newTagIndex() as MultiValueIndex<Doc, String>
    val labels = LabelIndex<Doc>()
    val d = testIndices<Doc>(single, multi, labels)
    d.insert(Doc("n2", "k2", publishedLabel()))
    d.update(Doc("n2", "k3", publishedLabel()))
    check(sorted(single.equal("k3")) == "[n2]" && sorted(multi.equal("k3")) == "[n2]")
    check(sorted(labels.equal("p", "t")) == "[n2]")
    d.delete(Doc("n2", null))
    check(sorted(single.equal("k3")) == "[]" && single.getKey("n2") == null)
    check(sorted(multi.equal("k3")) == "[]" && sorted(labels.equal("p", "t")) == "[]")
    val u = testIndices<Doc>(newKeyIndex(true))
    u.insert(Doc("n2", "k2"))
    var rejected = false
    try {
        u.insert(Doc("n3", "k2"))
    } catch (e: org.springframework.dao.DuplicateKeyException) {
        rejected = true
    }
    check(rejected)
}
