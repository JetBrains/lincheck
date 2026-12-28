// Verifier's test for F2, no second thread and no Lincheck: Telegram-Android @4a0740dc
// me.vkryl.core.reference.ReferenceList, whose Javadoc says it "allows modifying itself during iteration"
// (ReferenceList.java:34). Both shapes of F2 happen on one thread when a listener changes the list from its own
// callback, the way the app's lists are used on the main thread:
// 1. a listener unregisters and registers itself again: add() finds the listener still in `items` (indexOf, line 150)
//    and returns false (line 152); the pending removal is never cancelled (line 156) and unlock() applies it
//    (line 109), so the listener is gone;
// 2. a callback registers a listener and unregisters it again: remove() does not look into `itemsToAdd`
//    (indexOf, line 169) and returns false (line 171); unlock() adds the listener (line 113).
// String literals are interned, so the list's WeakReferences never clear.
import me.vkryl.core.reference.ReferenceList
import org.junit.Assert.assertEquals
import org.junit.Test

class FindingReferenceListReentrantTest {
    private fun names(list: ReferenceList<String>): String {
        val sb = StringBuilder()
        val it = list.iterator()
        while (it.hasNext()) sb.append(it.next())
        return sb.toString()
    }

    @Test fun singleThread() {
        val reAdd = ReferenceList<String>()
        reAdd.add("a")
        var removed = false
        var added = false
        val i1 = reAdd.iterator()
        while (i1.hasNext()) {
            i1.next()
            removed = reAdd.remove("a")
            added = reAdd.add("a")
        }
        val first = "remove(a)=$removed add(a)=$added after=[${names(reAdd)}]"

        val addRemove = ReferenceList<String>()
        addRemove.add("a")
        var added2 = false
        var removed2 = false
        val i2 = addRemove.iterator()
        while (i2.hasNext()) {
            i2.next()
            added2 = addRemove.add("b")
            removed2 = addRemove.remove("b")
        }
        val second = "add(b)=$added2 remove(b)=$removed2 after=[${names(addRemove)}]"

        println("listener re-registers itself during the iteration: $first")
        println("callback registers and unregisters a listener during the iteration: $second")
        assertEquals(
            "remove(a)=true add(a)=true after=[a] | add(b)=true remove(b)=true after=[a]",
            "$first | $second"
        )
    }
}
