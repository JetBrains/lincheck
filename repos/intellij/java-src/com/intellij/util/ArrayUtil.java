// STUB written for the JMM hunt: a subset of upstream platform/util/base/src/com/intellij/util/ArrayUtil.java
// (JetBrains/intellij-community c181c0d211ffb72f336f54d51deb5b4ed26e9ade). Only the members that the copied
// structures call are kept; their bodies are copied verbatim from upstream.
package com.intellij.util;

import java.lang.reflect.Array;
import java.util.Arrays;

public final class ArrayUtil {
  public static final int[] EMPTY_INT_ARRAY = ArrayUtilRt.EMPTY_INT_ARRAY;
  public static final Object[] EMPTY_OBJECT_ARRAY = ArrayUtilRt.EMPTY_OBJECT_ARRAY;

  public static final ArrayFactory<Object> OBJECT_ARRAY_FACTORY = ArrayUtil::newObjectArray;

  private ArrayUtil() { }

  public static int[] realloc(int[] array, int newSize) {
    if (newSize == 0) {
      return EMPTY_INT_ARRAY;
    }

    return array.length == newSize ? array : Arrays.copyOf(array, newSize);
  }

  public static <T> T[] realloc(T[] array, int newSize, ArrayFactory<? extends T> factory) {
    int oldSize = array.length;
    if (oldSize == newSize) {
      return array;
    }

    T[] result = factory.create(newSize);
    if (newSize == 0) {
      return result;
    }

    System.arraycopy(array, 0, result, 0, Math.min(oldSize, newSize));
    return result;
  }

  public static <T> T[] mergeArrays(T[] a1, T[] a2) {
    if (a1.length == 0) {
      return a2;
    }
    if (a2.length == 0) {
      return a1;
    }

    Class<T> class1 = getComponentType(a1);
    Class<T> class2 = getComponentType(a2);
    Class<T> aClass = class1.isAssignableFrom(class2) ? class1 : class2;

    T[] result = newArray(aClass, a1.length + a2.length);
    System.arraycopy(a1, 0, result, 0, a1.length);
    System.arraycopy(a2, 0, result, a1.length, a2.length);
    return result;
  }

  public static <T> T[] newArray(Class<T> type, int length) {
    //noinspection unchecked
    return (T[])Array.newInstance(type, length);
  }

  public static Object[] newObjectArray(int count) {
    return count == 0 ? ArrayUtilRt.EMPTY_OBJECT_ARRAY : new Object[count];
  }

  public static <T> Class<T> getComponentType(T[] collection) {
    //noinspection unchecked
    return (Class<T>)collection.getClass().getComponentType();
  }
}
