// MPAndroidChart v4.0.1 (MPChartLib) — com.github.mikephil.charting.utils.ObjectPool.recycle(list), single thread:
// the loop at ObjectPool.kt:108-112 marks and stores each instance before it checks the next one, and the pointer
// only moves at line 113. When the second instance is refused, the first one is left marked as stored in this pool
// although the pool does not hold it. Plain JUnit, no Lincheck: a sequential defect, recorded under Notes.
import com.github.mikephil.charting.utils.ObjectPool
import org.junit.Test

class ObjectPoolSequentialTest {
    @Test fun partialListRecycle() {
        val factory = ItemFactory()
        val pool = ObjectPool.create(2, Item(-1, factory)) // holds items 0 and 1, count 2
        val a = Item(100, factory)
        val b = Item(101, factory)
        pool.recycle(b)                                     // count 3
        val refused = try {
            pool.recycle(java.util.ArrayList<Item>(2).apply { add(a); add(b) }); "no exception"
        } catch (e: IllegalArgumentException) {
            e.message
        }
        val countAfter = pool.poolCount
        val again = try {
            pool.recycle(a); "ok"
        } catch (e: IllegalArgumentException) {
            e.message
        }
        val handedOut = (1..4).map { pool.get().id }       // empties the pool
        println("HUNT_OBSERVED refused='$refused' countAfter=$countAfter recycleAgain='$again' get x4=$handedOut")
        check(again == "ok") { "a is not in the pool, but recycle(a) is refused: $again" }
    }
}
