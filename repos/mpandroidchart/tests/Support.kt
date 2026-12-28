// Shared fixtures of the ObjectPool tests: a Poolable whose instances carry an id, so results are comparable.
import com.github.mikephil.charting.utils.ObjectPool

/** Hands out the ids of the instances a pool creates; only the pool calls it, in its constructor or under its lock. */
class ItemFactory {
    var next = 0
}

/** A pooled instance; the model object's [instantiate] creates the pool's own instances with ids 0, 1, 2, … */
class Item(val id: Int, private val factory: ItemFactory) : ObjectPool.Poolable() {
    override fun instantiate(): ObjectPool.Poolable = Item(factory.next++, factory)
}
