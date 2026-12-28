// Helpers shared by the ZIO tests: conversions between ZIO/Scala collections and Kotlin lists.
import zio.Chunk

/** Copies a ZIO chunk into a Kotlin list, so that Lincheck compares operation results with `equals`. */
fun <T> chunkToList(chunk: Chunk<T>): List<T?> {
    val result = ArrayList<T?>()
    val iterator = chunk.iterator()
    while (iterator.hasNext()) result.add(iterator.next())
    return result
}

/** A one-element Scala collection for the bulk operations (`offerAll`). */
@Suppress("UNCHECKED_CAST")
fun <T> scalaIterableOf(element: T): scala.collection.Iterable<T> =
    Chunk.single(element) as scala.collection.Iterable<T>
