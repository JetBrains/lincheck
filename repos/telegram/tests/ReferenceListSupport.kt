// Helpers shared by the me.vkryl.core.reference.ReferenceList tests.
import me.vkryl.core.reference.ReferenceList

/**
 * Three listeners, held strongly by the test for the whole invocation, so that the list's WeakReferences
 * (ReferenceCreator.newReference) never clear; [render] turns an iteration into the listener numbers, newest first.
 */
class ReferenceListFixture {
    val list = ReferenceList<Any>()
    private val items = arrayOf(Any(), Any(), Any())

    fun add(i: Int): Boolean = list.add(items[i])
    fun remove(i: Int): Boolean = list.remove(items[i])

    /** A complete iteration, as the app's notification loops do; returns e.g. "21" for items 2 and 1. */
    fun iterate(): String {
        val sb = StringBuilder()
        for (item in list) {
            var n = 0
            while (items[n] !== item) n++
            sb.append(n)
        }
        return sb.toString()
    }
}
