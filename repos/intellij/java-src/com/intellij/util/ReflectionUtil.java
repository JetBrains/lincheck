// STUB written for the JMM hunt: the two methods of upstream platform/util/src/com/intellij/util/ReflectionUtil.java
// (JetBrains/intellij-community c181c0d211ffb72f336f54d51deb5b4ed26e9ade) that VarHandleWrapper and
// com.intellij.util.containers.Unsafe call. getMethod is copied verbatim; getStaticFieldValue searches the class
// hierarchy like upstream's findAssignableField but without the interface walk and without logging.
package com.intellij.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

public final class ReflectionUtil {
  private ReflectionUtil() { }

  private static Method makeAccessible(Method method) {
    method.setAccessible(true);
    return method;
  }

  public static Method getMethod(Class<?> aClass, String name, Class<?>... parameters) {
    try {
      return makeAccessible(aClass.getMethod(name, parameters));
    }
    catch (NoSuchMethodException e) {
      return null;
    }
  }

  public static <T> T getStaticFieldValue(Class<?> objectClass, Class<T> fieldType, String fieldName) {
    for (Class<?> aClass = objectClass; aClass != null; aClass = aClass.getSuperclass()) {
      for (Field field : aClass.getDeclaredFields()) {
        if (fieldName.equals(field.getName()) && (fieldType == null || fieldType.isAssignableFrom(field.getType()))) {
          if (!Modifier.isStatic(field.getModifiers())) {
            throw new IllegalArgumentException("Field " + objectClass + "." + fieldName + " is not static");
          }
          field.setAccessible(true);
          try {
            //noinspection unchecked
            return (T)field.get(null);
          }
          catch (IllegalAccessException e) {
            return null;
          }
        }
      }
    }
    return null;
  }
}
