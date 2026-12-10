/*
 * Lincheck
 *
 * Copyright (C) 2019 - 2023 JetBrains s.r.o.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Lesser Public License for more details.
 *
 * You should have received a copy of the GNU General Lesser Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/lgpl-3.0.html>
 */

package org.jetbrains.lincheck.strategy.managed

import org.jetbrains.lincheck.trace.TraceContext
import org.jetbrains.lincheck.descriptors.*
import org.jetbrains.lincheck.util.*
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.*
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater
import java.util.concurrent.atomic.AtomicLongFieldUpdater
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import kotlin.reflect.KClass

typealias ValueMapper = (Types.Type, ValueID) -> OpaqueValue?

interface MemoryLocation {
    val objID: ObjectNumber
    val type: Types.Type
    val isFinal: Boolean get() = false

    fun read(valueMapper: ValueMapper): Any?
    fun write(value: Any?, valueMapper: ValueMapper)
}

val MemoryLocation.kClass: KClass<*>
    get() = type.getKClass()

fun ObjectTracker.getFieldAccessMemoryLocation(
    obj: Any?,
    className: String,
    fieldName: String,
    type: Types.Type,
    isStatic: Boolean,
    isFinal: Boolean,
): MemoryLocation {
    if (isStatic) {
        val field = resolveField(resolveClass(className = className), className, fieldName)
        return StaticFieldMemoryLocation(className, fieldName, type, field, isFinal)
    }
    val clazz = obj!!.javaClass
    // Objects created outside instrumented code may first become visible at a field access.
    val id = registerObjectIfAbsent(obj).objectNumber
    val field = resolveField(resolveClass(clazz, className), className, fieldName)
    return ObjectFieldMemoryLocation(clazz, id, field.declaringClass.name, fieldName, type, field, isFinal)
}

fun ObjectTracker.getArrayAccessMemoryLocation(array: Any, index: Int, type: Types.Type): MemoryLocation {
    val clazz = array.javaClass
    val id = registerObjectIfAbsent(array).objectNumber
    return ArrayElementMemoryLocation(clazz, id, index, type)
}

internal fun ObjectTracker.getAtomicAccessMemoryLocation(
    context: TraceContext,
    className: String,
    methodName: String,
    receiver: Any?,
    params: Array<Any?>,
    atomicMethodDescriptor: AtomicMethodDescriptor,
): MemoryLocation? {
    // a fence accesses no memory
    if (receiver == null || atomicMethodDescriptor.kind == AtomicMethodKind.FENCE) return null
    val info = atomicMethodDescriptor.getAtomicAccessInfo(context, receiver, params)
    val accessLocation = info.location
    return when (atomicMethodDescriptor.apiKind) {
        AtomicApiKind.ATOMIC_OBJECT -> {
            AtomicPrimitiveMemoryLocation(
                clazz = info.clazz!!,
                objID = registerObjectIfAbsent(info.obj!!).objectNumber,
                type = getAtomicType(receiver)!!,
            )
        }
        AtomicApiKind.ATOMIC_ARRAY -> {
            check(accessLocation is ArrayElementByIndexAccessLocation)
            getArrayAccessMemoryLocation(
                array = info.obj!!,
                index = accessLocation.index,
                type = getAtomicArrayType(receiver)!!,
            )
        }
        AtomicApiKind.ATOMIC_FIELD_UPDATER -> {
            check(accessLocation is FieldAccessLocation)
            val type = when {
                receiver is AtomicReferenceFieldUpdater<*,*> -> Types.OBJECT_TYPE
                receiver is AtomicLongFieldUpdater<*> -> Types.LONG_TYPE
                receiver is AtomicIntegerFieldUpdater<*> -> Types.INT_TYPE
                else -> unreachable()
            }
            getFieldAccessMemoryLocation(
                obj = info.obj,
                className = accessLocation.className,
                fieldName = accessLocation.fieldName,
                type = type,
                isStatic = (accessLocation is StaticFieldAccessLocation),
                isFinal = false,
            )
        }
        AtomicApiKind.VAR_HANDLE -> when (accessLocation) {
            is FieldAccessLocation -> {
                getFieldAccessMemoryLocation(
                    obj = info.obj,
                    className = accessLocation.className,
                    fieldName = accessLocation.fieldName,
                    type = getVarHandleAccessType(receiver)!!,
                    isStatic = (accessLocation is StaticFieldAccessLocation),
                    isFinal = atomicMethodDescriptor.isFinalFieldRead(accessLocation.fieldDescriptor),
                )
            }
            is ArrayElementByIndexAccessLocation -> {
                getArrayAccessMemoryLocation(
                    array = info.obj!!,
                    index = accessLocation.index,
                    type = getVarHandleAccessType(receiver)!!,
                )
            }
            else -> unreachable("Unexpected access location: $accessLocation")
        }
        AtomicApiKind.UNSAFE -> when (accessLocation) {
            is FieldAccessLocation -> {
                getFieldAccessMemoryLocation(
                    obj = info.obj,
                    className = accessLocation.className,
                    fieldName = accessLocation.fieldName,
                    type = parseUnsafeMethodAccessType(methodName)!!,
                    isStatic = (accessLocation is StaticFieldAccessLocation),
                    isFinal = atomicMethodDescriptor.isFinalFieldRead(accessLocation.fieldDescriptor),
                )
            }
            is ArrayElementByIndexAccessLocation -> {
                getArrayAccessMemoryLocation(
                    array = info.obj!!,
                    index = accessLocation.index,
                    type = parseUnsafeMethodAccessType(methodName)!!,
                )
            }
            else -> unreachable("Unexpected access location: $accessLocation")
        }
    }
}

/**
 * Whether this atomic (VarHandle, Unsafe) access reads a final field with final-field visibility semantics.
 *
 * Reads keep the guarantee in every access mode,
 * so that a stronger mode never admits an outcome the plain read of the same field forbids.
 * Read-modify-write accesses update the field after construction and get no such guarantee.
 */
private fun AtomicMethodDescriptor.isFinalFieldRead(fieldDescriptor: FieldDescriptor): Boolean =
    fieldDescriptor.isFinal && kind == AtomicMethodKind.GET

class StaticFieldMemoryLocation(
    val className: String,
    val fieldName: String,
    override val type: Types.Type,
    private val field: Field,
    // not derived from `field`:
    // atomic (VarHandle, Unsafe) accesses of a final field other than reads lack final-field semantics
    override val isFinal: Boolean,
) : MemoryLocation {

    override val objID: ObjectNumber = STATIC_OBJECT_NUMBER

    override fun read(valueMapper: ValueMapper): Any? {
        // return field.get(null)
        return readFieldViaUnsafe(null, field)
    }

    override fun write(value: Any?, valueMapper: ValueMapper) {
        // field.set(null, value)
        writeFieldViaUnsafe(null, field, value)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other)
            return true
        return (other is StaticFieldMemoryLocation)
                && (className == other.className)
                && (fieldName == other.fieldName)
    }

    override fun hashCode(): Int {
        var result = className.hashCode()
        result = 31 * result + fieldName.hashCode()
        return result
    }

    override fun toString(): String =
        "$className::$fieldName"

}

class ObjectFieldMemoryLocation(
    clazz: Class<*>,
    override val objID: ObjectNumber,
    val className: String,
    val fieldName: String,
    override val type: Types.Type,
    private val field: Field,
    // not derived from `field`:
    // atomic (VarHandle, Unsafe) accesses of a final field other than reads lack final-field semantics
    override val isFinal: Boolean,
) : MemoryLocation {

    init {
        check(objID != NULL_OBJECT_NUMBER)
    }

    val simpleClassName: String = clazz.simpleName

    override fun read(valueMapper: ValueMapper): Any? {
        // return field.get(valueMapper(OBJECT_TYPE, objID)?.unwrap())
        // `sun.misc.Unsafe.objectFieldOffset` refuses the fields of a `record` class (JEP 395),
        // so this falls back to reflection for them, as `readFieldSafely` already does elsewhere.
        return readFieldSafely(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), field).getOrThrow()
    }

    override fun write(value: Any?, valueMapper: ValueMapper) {
        // field.set(valueMapper(OBJECT_TYPE, objID)?.unwrap(), value)
        writeFieldViaUnsafe(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), field, value)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other)
            return true
        return (other is ObjectFieldMemoryLocation)
                && (objID == other.objID)
                && (className == other.className)
                && (fieldName == other.fieldName)
    }

    override fun hashCode(): Int {
        var result = objID.hashCode()
        result = 31 * result + className.hashCode()
        result = 31 * result + fieldName.hashCode()
        return result
    }

    override fun toString(): String {
        return "${objRepr(simpleClassName, objID)}::$fieldName"
    }

}

class ArrayElementMemoryLocation(
    clazz: Class<*>,
    override val objID: ObjectNumber,
    val index: Int,
    override val type: Types.Type,
) : MemoryLocation {

    init {
        check(objID != NULL_OBJECT_NUMBER)
    }

    val className: String = clazz.simpleName

    private val isPlainArray = clazz.isArray

    private val getMethod: Method? by lazy {
        if (isPlainArray) {
            return@lazy null
        }
        val resolvedClass = resolveClass(clazz)
        return@lazy resolvedClass.methods
            // TODO: can we use getOpaque() for atomic arrays here?
            .first { it.name == "get" }
            .apply { isAccessible = true }
    }

    private val setMethod by lazy {
        if (isPlainArray) {
            return@lazy null
        }
        val resolvedClass = resolveClass(clazz)
        return@lazy resolvedClass.methods
            // TODO: can we use setOpaque() for atomic arrays here?
            .first { it.name == "set" }
            .apply { isAccessible = true }
    }

    override fun read(valueMapper: ValueMapper): Any? {
        // TODO: also use unsafe?
        if (isPlainArray) {
            return ReflectArray.get(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), index)
        }
        return getMethod!!.invoke(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), index)
    }

    override fun write(value: Any?, valueMapper: ValueMapper) {
        if (isPlainArray) {
            ReflectArray.set(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), index, value)
            return
        }
        setMethod!!.invoke(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), index, value)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other)
            return true
        return (other is ArrayElementMemoryLocation)
                && (objID == other.objID)
                && (index == other.index)
    }

    override fun hashCode(): Int {
        var result = objID.hashCode()
        result = 31 * result + index
        return result
    }

    override fun toString(): String {
        return "${objRepr(className, objID)}[$index]"
    }

}

class AtomicPrimitiveMemoryLocation(
    clazz: Class<*>,
    override val objID: ObjectNumber,
    override val type: Types.Type,
) : MemoryLocation {

    init {
        require(objID != NULL_OBJECT_NUMBER)
    }

    val className: String = clazz.simpleName

    private val getMethod by lazy {
        // TODO: can we use getOpaque() here?
        // `Class.methods` has no specified order: a subclass that overloads `get` with extra parameters
        // (e.g. an indexed `get(int)`) must not shadow the real, no-argument `AtomicXxx.get()`.
        resolveClass(clazz).methods
            .first { it.name == "get" && it.parameterCount == 0 }
            .apply { isAccessible = true }
    }

    private val setMethod by lazy {
        // TODO: can we use setOpaque() here?
        // `Class.methods` has no specified order, and a subclass may declare another one-argument `set`
        // overload (e.g. `set(String)`) that would be picked before the real `AtomicXxx.set(value)` and then
        // crash when invoked with the atomic's value. The value type is exactly what `get()` returns, so
        // resolve the setter by that parameter type rather than by parameter count alone.
        val valueType = getMethod.returnType
        resolveClass(clazz).methods
            .first { it.name == "set" && it.parameterCount == 1 && it.parameterTypes[0] == valueType }
            .apply { isAccessible = true }
    }

    override fun read(valueMapper: ValueMapper): Any? {
        // TODO: also use unsafe?
        return getMethod.invoke(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap())
    }

    override fun write(value: Any?, valueMapper: ValueMapper) {
        // TODO: also use unsafe?
        setMethod.invoke(valueMapper(Types.OBJECT_TYPE, objID.toLong())?.unwrap(), value)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other)
            return true
        return (other is AtomicPrimitiveMemoryLocation)
                && (objID == other.objID)
    }

    override fun hashCode(): Int {
        return objID.hashCode()
    }

    override fun toString(): String {
        check(objID != NULL_OBJECT_NUMBER)
        return objRepr(className, objID)
    }

}

internal fun objRepr(className: String, objID: ObjectNumber): String {
    return when (objID) {
        NULL_OBJECT_NUMBER -> "null"
        else -> "$className@$objID"
    }
}
