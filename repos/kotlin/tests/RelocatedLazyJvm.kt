// Relocated copy of the two thread-safe lazy implementations of kotlin-stdlib 2.5.0, for the checker only.
//
// Why a copy: Lincheck never instruments classes whose name starts with `kotlin.` (except collections, ranges,
// random, coroutines and ThreadsKt: shouldTransform of ModelCheckingDefaultTransformationProfile and
// ExperimentalModelCheckingTransformationProfile, lincheck-src/jvm-agent/.../TransformationProfile.kt), so the shipped
// kotlin.SynchronizedLazyImpl and kotlin.SafePublicationLazyImpl run as black boxes: their field accesses and their
// monitor are invisible to all three checkers (see LazyShippedTest and LazyRacyPublicationTest).
//
// What was copied, from the kotlin-stdlib-2.5.0 sources jar (repos/kotlin/sources):
//   - SynchronizedLazyImpl and SafePublicationLazyImpl: jvmMain/kotlin/util/LazyJVM.kt lines 63-150, verbatim;
//   - UNINITIALIZED_VALUE and InitializedLazyImpl: commonMain/kotlin/util/Lazy.kt lines 90 and 116-122, verbatim;
//   - throwReadObjectNotSupported: jvmMain/kotlin/internal/serializationUtil.kt lines 11-13, without `actual` and
//     `@InlineOnly` (both are only legal inside the stdlib).
// Changed: the package (kotlin -> hunt.relocated) and the import list (java.io.Serializable stands for the stdlib's
// internal typealias kotlin.Serializable). New test code: the two factory functions at
// the end, which stand for `lazy(SYNCHRONIZED) {}` and `lazy(PUBLICATION) {}` (LazyJVM.kt:41-46).
// kotlinc 2.2 compiles the copy; the field declarations, their order, access modes and the code are the stdlib's.
package hunt.relocated

import java.io.InvalidObjectException
import java.io.ObjectInputStream
import java.io.Serializable

internal inline fun throwReadObjectNotSupported(): Nothing {
    throw InvalidObjectException("Deserialization is supported via proxy only")
}

internal object UNINITIALIZED_VALUE

internal class InitializedLazyImpl<out T>(override val value: T) : Lazy<T>, Serializable {

    override fun isInitialized(): Boolean = true

    override fun toString(): String = value.toString()

}


private class SynchronizedLazyImpl<out T>(initializer: () -> T, lock: Any? = null) : Lazy<T>, Serializable {
    private var initializer: (() -> T)? = initializer

    @Volatile
    private var _value: Any? = UNINITIALIZED_VALUE

    // final field to ensure safe publication of 'SynchronizedLazyImpl' itself through
    // var lazy = lazy() {}
    private val lock = lock ?: this

    override val value: T
        get() {
            val _v1 = _value
            if (_v1 !== UNINITIALIZED_VALUE) {
                @Suppress("UNCHECKED_CAST")
                return _v1 as T
            }

            return synchronized(lock) {
                val _v2 = _value
                if (_v2 !== UNINITIALIZED_VALUE) {
                    @Suppress("UNCHECKED_CAST") (_v2 as T)
                } else {
                    val typedValue = initializer!!()
                    _value = typedValue
                    initializer = null
                    typedValue
                }
            }
        }

    override fun isInitialized(): Boolean = _value !== UNINITIALIZED_VALUE

    override fun toString(): String = if (isInitialized()) value.toString() else "Lazy value not initialized yet."

    private fun writeReplace(): Any = InitializedLazyImpl(value)
}


private class SafePublicationLazyImpl<out T>(initializer: () -> T) : Lazy<T>, Serializable {
    @Volatile
    private var initializer: (() -> T)? = initializer

    @Volatile
    private var _value: Any? = UNINITIALIZED_VALUE

    // Artificial final field to ensure safe publication of 'SafePublicationLazyImpl' itself through
    // var lazy = lazy() {}
    @Suppress("unused")
    private val final: Any = UNINITIALIZED_VALUE

    override val value: T
        get() {
            val value = _value
            if (value !== UNINITIALIZED_VALUE) {
                @Suppress("UNCHECKED_CAST")
                return value as T
            }

            val initializerValue = initializer
            // if we see null in initializer here, it means that the value is already set by another thread
            if (initializerValue != null) {
                val newValue = initializerValue()
                if (valueUpdater.compareAndSet(this, UNINITIALIZED_VALUE, newValue)) {
                    initializer = null
                    return newValue
                }
            }
            @Suppress("UNCHECKED_CAST")
            return _value as T
        }

    override fun isInitialized(): Boolean = _value !== UNINITIALIZED_VALUE

    override fun toString(): String = if (isInitialized()) value.toString() else "Lazy value not initialized yet."

    private fun writeReplace(): Any = InitializedLazyImpl(value)

    private fun readObject(input: ObjectInputStream): Unit = throwReadObjectNotSupported()

    companion object {
        private val valueUpdater = java.util.concurrent.atomic.AtomicReferenceFieldUpdater.newUpdater(
            SafePublicationLazyImpl::class.java,
            Any::class.java,
            "_value"
        )
    }
}

// ---- test code: factories for the two copies

fun <T> relocatedSynchronizedLazy(initializer: () -> T): Lazy<T> = SynchronizedLazyImpl(initializer)

fun <T> relocatedPublicationLazy(initializer: () -> T): Lazy<T> = SafePublicationLazyImpl(initializer)
