// STUB written for the JMM hunt (not upstream code). Upstream RecursionManager.markStack() returns a stamp whose
// mayCacheNow() is false only when recursion prevention happened on the current thread (a thread-local counter)
// between markStack() and mayCacheNow(). The tests never recurse, so the stamp of this stub always allows caching.
// Like upstream, every call allocates a new stamp object.
package com.intellij.openapi.util;

public final class RecursionManager {
  private RecursionManager() {
  }

  private static final class AlwaysCacheStamp implements RecursionGuard.StackStamp {
    @Override
    public boolean mayCacheNow() {
      return true;
    }
  }

  public static RecursionGuard.StackStamp markStack() {
    return new AlwaysCacheStamp();
  }
}
