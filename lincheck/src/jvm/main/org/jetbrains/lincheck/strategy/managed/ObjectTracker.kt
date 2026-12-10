/*
 * Lincheck
 *
 * Copyright (C) 2019 - 2024 JetBrains s.r.o.
 *
 * This Source Code Form is subject to the terms of the
 * Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed
 * with this file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package org.jetbrains.lincheck.strategy.managed

import org.jetbrains.lincheck.util.*
import org.jetbrains.lincheck.util.collections.*
import sun.nio.ch.lincheck.Injections
import sun.nio.ch.lincheck.WeakIdentityReference
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.*
import kotlin.coroutines.Continuation
import kotlin.reflect.KClass

/**
 * Tracks objects and changes in object graph topology.
 *
 * The object tracker allows registering objects within the managed strategy,
 * assigning to each object a unique serial number and unique id.
 *
 * The unique serial number is a 32-bit integer number.
 * Assuming the deterministic execution, the serial numbers are guaranteed to be generated in the same order,
 * providing a persistent objects numeration between different re-runs of the same program execution.
 *
 * The unique object id is a 64-bit integer number, constructed from
* the object's serial number and its identity hash code 
* (or regular `hashCode` in case of immutable objects).
 *
 * The registered objects are associated with the registry entries [ObjectEntry],
 * keeping object's serial number, its identity/regular hash code, a weak reference to the object,
 * an optional strong reference to prevent garbage collection,
 * and potentially, other meta-data (defined by the concrete implementations of the interface).
 *
 * The tracker allows retrieving the registry entry either by the object reference itself or by unique object id.
 * In this way, the tracker allows to:
 *   - get an object by its object id: `ObjectId -> Object`;
 *   - get an object id by the object itself: `Object -> ObjectId`.
 */
interface ObjectTracker {

    /**
     * Represents the kind of object being tracked.
     *
     * Can be either:
     *   - [NEW] - Newly created object registered in the tracker.
     *   - [EXTERNAL] - External object registered in the tracker.
     */
    enum class ObjectKind { NEW, EXTERNAL }

    /**
     * Registers a thread with the given id in the object tracker.
     *
     * @param threadId the id of the thread to register.
     * @param thread the thread object to register.
     */
    fun registerThread(threadId: Int, thread: Thread)

    /**
     * Retrieves the registry entry associated with the given unique object number.
     *
     * @param objNumber the object number to retrieve the corresponding entry for.
     * @return the corresponding [ObjectEntry], or null if no entry is associated with the given object number.
     */
    fun lookupByNumber(objNumber: Int): ObjectEntry?

    /**
     * Retrieves the registry entry associated with the given object id.
     *
     * @param id the object id to retrieve the corresponding entry for.
     * @return the corresponding [ObjectEntry],
     *   or null if no entry is associated with the given object id.
     */
    operator fun get(id: ObjectID): ObjectEntry?

    /**
     * Retrieves the registry entry associated with the given object.
     *
     * @param obj the object to retrieve the corresponding entry for.
     *   Null value denotes a phantom static object, which is considered to be an owner of all static fields.
     * @return the corresponding [ObjectEntry],
     *   or null if no entry is associated with the given object.
     */
    operator fun get(obj: Any?): ObjectEntry?

    /**
     * Registers a newly created object in the object tracker.
     *
     * @param obj the object to be registered.
     * @return the registry entry for the new object.
     */
    fun registerNewObject(obj: Any): ObjectEntry

    /**
     * Registers an externally created object in the object tracker.
     * An external object is an object created outside the analyzed code,
     * but that nonetheless leaked into the analyzed code and thus needs to be tracked as well.
     *
     * @param obj the external object to be registered.
     * @return the registered object entry for the external object.
     */
    fun registerExternalObject(obj: Any): ObjectEntry

    /**
     * This method is used to register a link between two objects in the object tracker.
     * The link is established from the object specified by the [fromObject] parameter
     * to the object specified by the [toObject] parameter.
     *
     * @param fromObject the object from which the link originates.
     *   Null value indicates a link from a phantom static object through some static field.
     * @param toObject the object to which the link points.
     */
    fun registerObjectLink(fromObject: Any?, toObject: Any?)

    /**
      * Determines whether the specified object should be tracked.
      *
      * @param obj the object to be checked.
      * @return true if the object should be tracked, false otherwise.
      */
    fun shouldTrackObject(obj: Any): Boolean

    /**
     * Determines whether accesses to the fields of the given object should be tracked.
     *
     * @param obj the object to check for tracking. Null value indicates access to a phantom static object.
     * @return true if the object's accesses should be tracked, false otherwise.
     */
    fun shouldTrackObjectAccess(obj: Any?): Boolean

    /**
     * Enumerates all tracked objects registered within the object tracker.
     *
     * @return A sequence of [ObjectEntry] instances representing the tracked objects.
     */
    fun enumerateObjectEntries(): Sequence<ObjectEntry>

    /**
     * Retains only the entries in the object tracker that match the given predicate.
     *
     * @param predicate a condition that determines which entries should be retained.
     */
    fun retain(predicate: (ObjectEntry) -> Boolean)

    /**
     * Resets the state of the object tracker, removing all registered object entries.
     */
    fun reset()
}

/**
 * Registers an object in the tracker if it is not already present.
 * If the object is already registered, returns its corresponding entry.
 *
 * @param obj the object to be registered if absent.
 * @return the registered entry associated with the given object.
 */
fun ObjectTracker.registerObjectIfAbsent(obj: Any): ObjectEntry =
    get(obj) ?: registerExternalObject(obj)

/**
 * A typealias for representing an object identifier.
 *
 * The unique object id is a 64-bit integer number, constructed from
 * the object's serial number and its identity hash code.
 *
 * @see ObjectTracker
 */
typealias ObjectID = Long

/**
 * A type alias for representing a unique serial number of registered objects.
 */
typealias ObjectNumber = Int

/**
 * Represents an entry for the tracked object.
 *
 * @property objectNumber A unique serial number for the object.
 * @property objectHashCode The identity hash code of the object.
 *   If the object is immutable, then its regular hash code is used instead.
 * @property objectDisplayNumber The number used in string representation of the object.
 * @property objectWeakReference A weak reference to the associated object.
 * @property objectKind Whether the object is an external or a new object
 * @property objectStrongReference An optional strong reference to the associated object.
 *      It exists solely to prevent garbage collection of the tracked object
 */
open class ObjectEntry(
    val objectNumber: Int,
    val objectHashCode: Int,
    val objectDisplayNumber: Int,
    val objectKind: ObjectTracker.ObjectKind,
    val objectWeakReference: WeakReference<Any>,
    val objectStrongReference: Any? = null,
)

/**
 * A unique identifier of an object.
 *
 * The identifier is a 64-bit integer number, formed by combining its serial number and hash code.
 * The serial number [ObjectEntry.objectNumber] is stored in the higher 32-bits of the id, while
 * the identity hash code [ObjectEntry.objectHashCode] is stored in the lower 32-bits.
 */
val ObjectEntry.objectID: ObjectID get() =
    (objectNumber.toLong() shl 32) + objectHashCode.toLong()

/**
 * Extracts and returns the object number from the given object id.
 */
fun ObjectID.getObjectNumber(): Int =
    (this ushr 32).toInt()

/**
 * Extracts and returns the identity hash code of the object from the given object id.
 *
 * @return The integer hash code derived from the ObjectID.
 */
fun ObjectID.getObjectHashCode(): Int =
    this.toInt()

/**
 * Retrieves the unique serial object number for the given object.
 * If an object is not registered in the tracker, returns -1.
 *
 * @param obj the object for which the object number is to be retrieved.
 * @return the unique object number if the object is registered in the tracker,
 *   or -1 if no entry is associated with the given object.
 */
fun ObjectTracker.getObjectNumberOrDefault(obj: Any): Int =
    get(obj)?.objectNumber ?: -1

/**
 * Retrieves the unique serial object number for the given object.
 *
 * An object the tracker has not seen yet, e.g., a monitor created in uninstrumented code,
 * is registered as an external object.
 *
 * @param obj the object for which the object number is to be retrieved.
 * @return the unique object number of the object.
 */
fun ObjectTracker.getObjectNumber(obj: Any): Int =
    registerObjectIfAbsent(obj).objectNumber

/**
 * Retrieves the display number of a given object.
 *
 * @param obj the object for which the display number is to be retrieved.
 * @return the display number of the object if it exists; otherwise, -1 if the object is not registered.
 */
fun ObjectTracker.getObjectDisplayNumber(obj: Any): Int =
    get(obj)?.objectDisplayNumber ?: -1

/**
 * Enumerates all objects currently tracked by the object tracker,
 * assigning each object its display number as determined by the object tracker.
 *
 * Enumeration is required for the Plugin as we want to see on the diagram if some object was replaced by a new one.
 * Uses the same a numeration map as the trace reporter via [getObjectDisplayNumber] method, so objects have the
 * same numbers, as they have in the trace.
 *
 * @return a map associating each reachable object with its display number;
 *   the map compares its keys by reference, so that `equals` and `hashCode` of the objects are not called.
 */
internal fun ObjectTracker.enumerateAllObjects(): Map<Any, Int> {
    val objectNumberMap = IdentityHashMap<Any, Int>()
    for (objectEntry in enumerateObjectEntries()) {
        val obj = objectEntry.objectWeakReference.get() ?: continue
        objectNumberMap[obj] = objectEntry.objectDisplayNumber
    }
    return objectNumberMap
}

/**
 * Enumerates all objects reachable from the given root object,
 * assigning each object its display number as determined by the object tracker.
 *
 * Enumeration is required for the Plugin as we want to see on the diagram if some object was replaced by a new one.
 * Uses the same a numeration map as the trace reporter via [getObjectDisplayNumber] method, so objects have the
 * same numbers, as they have in the trace.
 *
 * @param root the object from which the traversal begins.
 * @return a map associating each reachable object with its display number;
 *   the map compares its keys by reference, so that `equals` and `hashCode` of the objects are not called.
 */
internal fun ObjectTracker.enumerateReachableObjects(root: Any): Map<Any, Int> {
    val objectNumberMap = IdentityHashMap<Any, Int>()
    val shouldEnumerateRecursively = { obj: Any ->
        obj !is CharSequence &&
        obj !is Continuation<*>
    }
    traverseObjectGraph(root,
        config = ObjectGraphTraversalConfig(
            traverseEnumObjects = false,
            promoteAtomicObjects = true,
        ),
        onObject = { obj ->
            objectNumberMap[obj] = getObjectDisplayNumber(obj)
            shouldEnumerateRecursively(obj)
        },
    )
    return objectNumberMap
}

/**
 * Generates a string representation of an object.
 *
 * Provides an adorned string representation for null values, primitive types, strings, enums,
 * and some other types of objects.
 * All other objects are represented in the format `className#objectNumber`.
 *
 * @param obj the object to generate a textual representation for.
 * @return a string representation of the specified object.
 */
fun ObjectTracker.getObjectRepresentation(obj: Any?): String = when {
    // null is displayed as is
    obj == null -> "null"

    // unit is displayed simply as "Unit"
    obj === Unit -> "Unit"

    // chars and strings are wrapped in quotes.
    obj is Char   -> "\'$obj\'"
    obj is String -> "\"$obj\""

    // immutable types (including primitive types) have trivial `toString` implementation
    obj.isImmutable -> obj.toString()

    // Add specific support for `Symbol` from Kotlin Coroutines,
    // just because we care about coroutine developers.
    obj.isCoroutinesSymbol -> obj.toString()

    // for enum types, we display their name
    obj is Enum<*> -> obj.name

    obj is Pair<*, *> ->
        "(${getObjectRepresentation(obj.first)}, ${getObjectRepresentation(obj.second)})"

    obj is Triple<*, *, *> ->
        "(${getObjectRepresentation(obj.first)}, ${getObjectRepresentation(obj.second)}, ${getObjectRepresentation(obj.third)})"

    obj is Class<*> -> "${obj.simpleName}.class"
    obj is KClass<*> -> "${obj.simpleName}.kclass"

    else -> {
        // special representation for anonymous classes
        runCatching {
            if (obj.javaClass.isAnonymousClass && !obj.hasSpecialClassNameRepresentation()) {
                return obj.javaClass.anonymousClassSimpleName
            }
        }

        // all other objects are represented as `className#objectNumber`
        runCatching {
            val className = objectClassNameRepresentation(obj)
            val objectDisplayNumber = registerObjectIfAbsent(obj).objectDisplayNumber
            "$className#$objectDisplayNumber"
        }
        // There is a Kotlin compiler bug that leads to exception
        // `java.lang.InternalError: Malformed class name`
        // when trying to query for a class name of an anonymous class on JDK 8:
        // - https://youtrack.jetbrains.com/issue/KT-16727/
        // in such a case we fall back to returning `<unknown>` class name.
        .getOrElse { "<unknown>" }
    }
}

private val Class<*>.anonymousClassSimpleName: String get() {
    // Split by the package separator and return the result if this is not an inner class.
    val withoutPackage = name.substringAfterLast('.')
    if (!withoutPackage.contains("$")) return withoutPackage
    // Extract the last named inner class followed by any "$<number>" patterns using regex.
    val regex = """(.*\$)?([^\$.\d]+(\$\d+)*)""".toRegex()
    val matchResult = regex.matchEntire(withoutPackage)
    return matchResult?.groups?.get(2)?.value ?: withoutPackage
}

private fun objectClassNameRepresentation(obj: Any): String = when (obj) {
    is IntArray     -> "IntArray"
    is ShortArray   -> "ShortArray"
    is CharArray    -> "CharArray"
    is ByteArray    -> "ByteArray"
    is BooleanArray -> "BooleanArray"
    is DoubleArray  -> "DoubleArray"
    is FloatArray   -> "FloatArray"
    is LongArray    -> "LongArray"
    is Array<*>     -> "Array<${obj.javaClass.componentType.simpleName}>"

    else -> {
        val specialClassNameRepresentation = obj.getSpecialClassNameRepresentation()
        specialClassNameRepresentation?.name ?: obj.javaClass.simpleName
    }
}

private data class ClassNameRepresentation(
    val name: String,
    val classKey: Class<*>,
    val displayNumerationOffset: Int = 0,
)

private fun Any.getSpecialClassNameRepresentation(): ClassNameRepresentation? = when {
    this is Thread                                -> ThreadClassNameRepresentation
    isJavaLambdaClass(javaClass.name)             -> LambdaClassNameRepresentation
    this is Continuation<*>                       -> ContinuationClassNameRepresentation
    else                                          -> null
}

private val ThreadClassNameRepresentation       = ClassNameRepresentation("Thread", Thread::class.java, displayNumerationOffset = -1)
private val LambdaClassNameRepresentation       = ClassNameRepresentation("Lambda", Lambda::class.java)
private val ContinuationClassNameRepresentation = ClassNameRepresentation("Continuation", Continuation::class.java)


private fun Any.hasSpecialClassNameRepresentation(): Boolean =
    getSpecialClassNameRepresentation() != null

/**
 * Since lambdas do not have a specific type, this class is used as a class key in [ClassNameRepresentation].
 */
private class Lambda

/**
 * Abstract base class for tracking objects.
 *
 * It provides an implementation for registering, retrieving, updating,
 * and managing objects and their entries in the registry.
 *
 * @param shouldOverwriteNewObjectsIdentityHashCode enables overwriting of the hash code of newly created objects.
 *   If true, a physical overwriting of the identity hash code in the object's header using Unsafe API.
 *   This provides deterministic behavior of the identity hash codes between replays of the same execution.
 *   Without this option enabled, the instrumentation only intercepts `hashCode()` and `identityHashCode()`
 *   calls in the instrumented code, skipping hash codes interception in ignored uninstrumented classes.
 *   With this option enabled, for every object whose creation was intercepted,
 *   the hash code will be overwritten, and thus all classes (both instrumented and uninstrumented)
 *   will observe the same intercepted hash code value.
 *
 */
open class BaseObjectTracker(
    val shouldOverwriteNewObjectsIdentityHashCode: Boolean = true
) : ObjectTracker {

    /**
     * Indicates whether the object tracker should track immutable value objects (false by default).
     */
    open val shouldTrackImmutableValues: Boolean = false

    // counter of all registered objects
    private var objectCounter = 0

    // index of all registered objects
    protected val objectIndex = HashMap<IdentityHashCode, MutableList<ObjectEntry>>()
    protected val objectNumberIndex = HashMap<Int, ObjectEntry>();

    // reference queue keeping track of garbage-collected objects
    private val referenceQueue = ReferenceQueue<Any>()

    // per-class numeration map, used to assign display numbers of objects
    private val perClassObjectNumeration = WeakHashMap<Class<*>, Int>()

    /**
     * Method responsible for creating an instance of [ObjectEntry] for tracking an object in the system.
     * Derived classes may override this method to create their own customized instances of [ObjectEntry]
     * with additional meta-data.
     */
    protected open fun createObjectEntry(
        objNumber: Int,
        objHashCode: Int,
        objDisplayNumber: Int,
        obj: Any,
        kind: ObjectTracker.ObjectKind = ObjectTracker.ObjectKind.NEW,
    ): ObjectEntry {
        return ObjectEntry(
            objNumber,
            objHashCode,
            objDisplayNumber,
            objectKind = kind,
            objectWeakReference = createWeakReference(obj),
            objectStrongReference = null,
        )
    }

    protected fun createWeakReference(obj: Any): WeakReference<Any> = WeakIdentityReference(obj, referenceQueue)

    protected fun computeObjectDisplayNumber(obj: Any): Int {
        val classRepr = obj.getSpecialClassNameRepresentation()
        val objClassKey = classRepr?.classKey ?: obj.javaClass
        val offset = classRepr?.displayNumerationOffset ?: 0
        return perClassObjectNumeration.update(objClassKey, default = offset) { it + 1 }
    }

    fun compareObjects(left: Any?, right: Any?): Boolean {
        if (left.isImmutable && right.isImmutable) return left == right
        else return left === right
    }

    private fun getObjectHashCode(obj: Any?): Int {
        if (obj.isImmutable) return obj.hashCode()
        else return System.identityHashCode(obj)
    }


    override fun registerThread(threadId: Int, thread: Thread) {
        registerObjectIfAbsent(thread)
    }

    override fun registerNewObject(obj: Any): ObjectEntry {
        if (shouldOverwriteNewObjectsIdentityHashCode) {
            overwriteIdentityHashCode(obj)
        }
        return registerObject(ObjectTracker.ObjectKind.NEW, obj)
    }

    override fun registerExternalObject(obj: Any): ObjectEntry =
        registerObject(ObjectTracker.ObjectKind.EXTERNAL, obj)

    private fun registerObject(kind: ObjectTracker.ObjectKind, obj: Any): ObjectEntry {
        check(obj.isImmutable implies shouldTrackImmutableValues)
        cleanup()
        val entry = createObjectEntry(
            objNumber = ++objectCounter,
            objHashCode = getObjectHashCode(obj),
            objDisplayNumber = computeObjectDisplayNumber(obj),
            obj = obj,
            kind = kind,
        )
        objectIndex.updateInplace(entry.objectHashCode, default = mutableListOf()) {
            cleanup()
            add(entry)
        }
        objectNumberIndex.put(entry.objectNumber, entry)
        return entry
    }

    override fun registerObjectLink(fromObject: Any?, toObject: Any?) {}

    override fun shouldTrackObject(obj: Any): Boolean =
        obj !== Injections.UNINITIALIZED_THIS &&
        !obj.isPrimitive &&
        (obj.isImmutable implies shouldTrackImmutableValues)

    override fun shouldTrackObjectAccess(obj: Any?): Boolean =
        obj !== Injections.UNINITIALIZED_THIS // track all initialized accesses by default

    private fun getEntries(objHashCode: IdentityHashCode): List<ObjectEntry>? {
        val entries = objectIndex[objHashCode] ?: return null
        entries.cleanup()
        if (entries.isEmpty()) {
            objectIndex.remove(objHashCode)
            return null
        }
        return entries
    }

    override fun lookupByNumber(objNumber: Int): ObjectEntry? {
        return objectNumberIndex[objNumber]
    }

    override operator fun get(id: ObjectID): ObjectEntry? {
        val objNumber = id.getObjectNumber()
        val objHashCode = id.getObjectHashCode()
        val entries = getEntries(objHashCode) ?: return null
        return entries.find { it.objectNumber == objNumber }
    }

    override operator fun get(obj: Any?): ObjectEntry? {
        val objHashCode = getObjectHashCode(obj)
        val entries = getEntries(objHashCode) ?: return null
        return entries.find { compareObjects(it.objectWeakReference.get(), obj) }
    }

    override fun enumerateObjectEntries(): Sequence<ObjectEntry> =
        objectIndex.values.asSequence().flatten()

    override fun retain(predicate: (ObjectEntry) -> Boolean) {
        objectIndex.values.retainAll { entries ->
            entries.cleanup()
            entries.retainAll(predicate)
            entries.isNotEmpty()
        }
        objectNumberIndex.values.retainAll(predicate)
    }

    override fun reset() {
        objectCounter = 0
        objectIndex.clear()
        objectNumberIndex.clear()
        referenceQueue.clear()
        perClassObjectNumeration.clear()
    }

    /**
     * Removes garbage-collected objects from the object tracker.
     */
    private fun cleanup() {
        while (true) {
            val objReference = referenceQueue.poll() ?: break
            val objHashCode = (objReference as WeakIdentityReference).hashCode()
            val entries = objectIndex[objHashCode] ?: continue
            entries.cleanup()
            if (entries.isEmpty()) {
                objectIndex.remove(objHashCode)
            }
        }
    }

    /**
     * Removes entries from the list where the associated object has been garbage collected.
     */
    private fun MutableList<ObjectEntry>.cleanup() {
        retainAll {
            val isAlive = (it.objectWeakReference.get() != null)
            if (!isAlive) {
                objectNumberIndex.remove(it.objectNumber)
            }
            return@retainAll isAlive
        }
    }

    // For debugging
    override fun toString(): String {
        return "${objectIndex.entries.map { idToEntries -> 
            "#${idToEntries.key} -> [${idToEntries.value.map { objectEntry -> objectEntry.objectWeakReference.get() }.joinToString()}]" 
        }.joinToString("\n")}"
    }

    private fun overwriteIdentityHashCode(obj: Any) {
        // Use a non-zero identity hash code: zero is treated by HotSpot as "hash not yet set"
        // and may be overwritten by a later identityHashCode/hashCode call.
        UnsafeHolder.UNSAFE.putInt(obj, IDENTITY_HASHCODE_OFFSET, DETERMINISTIC_IDENTITY_HASHCODE)
    }
}

private fun ReferenceQueue<Any>.clear() {
    while (true) {
        poll() ?: break
    }
}

private typealias IdentityHashCode = Int

/**
 * Offset (in bytes) of identity hashcode in an object header.
 *
 * The memory layout of object header mark work from [2] (on 64 bits architectures):
 * | unused:25 hash:31 -->| unused:1   age:4    biased_lock:1 lock:2 (normal object) |
 * So the hash code starts after the 1st byte (1 unused + 4 age bits + 3 lock bits = 8 bits).
 *
 * Links:
 *   [1] JVM Anatomy Quark #26: Identity Hash Code:
 *   <a href="https://shipilev.net/jvm/anatomy-quarks/26-identity-hash-code/#_hashcode_storage">JVM Anatomy Quark #26: Identity Hash Code</a>
 *
 *   [2] OpenJDK object header source code:
 *   <a href="https://hg.openjdk.org/jdk8/jdk8/hotspot/file/87ee5ee27509/src/share/vm/oops/markOop.hpp">
 *
 * TODO:
 *   1. Check on 32 bits architectures.
 *   2. Re-check if CAS is needed to account for concurrent GC.
 *   3. Re-check wrt. compact identity hash codes:
 *      https://wiki.openjdk.org/display/lilliput/Compact+Identity+Hashcode
 */
private const val IDENTITY_HASHCODE_OFFSET = 1L

// We use `1` rather than `0` because HotSpot interprets a zero hashcode slot in the object header
// as "hashCode has not been computed yet" and is then free to overwrite it on the next
// `Object.hashCode()` / `System.identityHashCode()` call, destroying determinism.
// Any non-zero value works; `1` is the smallest such value and is also the default placeholder
// used by other "deterministic hash" patches.
private const val DETERMINISTIC_IDENTITY_HASHCODE = 1
