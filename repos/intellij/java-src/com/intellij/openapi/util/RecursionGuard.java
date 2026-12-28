// STUB written for the JMM hunt: only the StackStamp interface of upstream
// platform/util/src/com/intellij/openapi/util/RecursionGuard.java
// (JetBrains/intellij-community c181c0d211ffb72f336f54d51deb5b4ed26e9ade), which ClearableLazyValue uses.
package com.intellij.openapi.util;

public abstract class RecursionGuard<Key> {
  RecursionGuard() {
  }

  public interface StackStamp {
    boolean mayCacheNow();
  }
}
