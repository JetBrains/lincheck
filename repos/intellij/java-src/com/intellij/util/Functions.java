// STUB written for the JMM hunt: the identity() part of upstream platform/util/src/com/intellij/util/Functions.java
// (JetBrains/intellij-community c181c0d211ffb72f336f54d51deb5b4ed26e9ade), copied verbatim; the rest is dropped
// because it needs com.intellij.openapi.util.Pair.
package com.intellij.util;

public final class Functions {
  private static final Function.Mono<?> ID = new Function.Mono<Object>() {
    @Override
    public Object fun(Object o) {
      return o;
    }

    @Override
    public String toString() {
      return "Functions.ID";
    }
  };

  public static <A, B> Function<A, B> identity() {
    //noinspection unchecked
    return (Function<A, B>)ID;
  }
}
