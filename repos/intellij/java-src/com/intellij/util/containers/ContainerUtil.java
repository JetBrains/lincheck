// STUB written for the JMM hunt: the map2Set overloads of upstream
// platform/util/src/com/intellij/util/containers/ContainerUtil.java
// (JetBrains/intellij-community c181c0d211ffb72f336f54d51deb5b4ed26e9ade), which
// LockFreeCopyOnWriteArrayList.addAllAbsent calls. Bodies as upstream, except that the result is returned as is
// (upstream wraps it with Collections.unmodifiableSet depending on a system property).
package com.intellij.util.containers;

import com.intellij.util.Function;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class ContainerUtil {
  private ContainerUtil() { }

  public static <T, V> Set<V> map2Set(T[] array, Function<? super T, ? extends V> mapper) {
    if (array.length == 0) {
      return Collections.emptySet();
    }
    Set<V> set = new HashSet<>(array.length);
    for (T t : array) {
      set.add(mapper.fun(t));
    }
    return set;
  }

  public static <T, V> Set<V> map2Set(Collection<? extends T> collection, Function<? super T, ? extends V> mapper) {
    if (collection.isEmpty()) {
      return Collections.emptySet();
    }
    Set<V> set = new HashSet<>(collection.size());
    for (T t : collection) {
      set.add(mapper.fun(t));
    }
    return set;
  }
}
