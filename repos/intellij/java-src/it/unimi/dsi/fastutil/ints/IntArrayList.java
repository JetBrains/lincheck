// STUB written for the JMM hunt (not fastutil code): the four methods of it.unimi.dsi.fastutil.ints.IntArrayList
// that ConcurrentBitSet.readFrom(DataInputStream) calls. That deserialization path is not exercised by the tests.
package it.unimi.dsi.fastutil.ints;

import java.util.Arrays;

public class IntArrayList {
  private int[] a = new int[16];
  private int size;

  public void ensureCapacity(int capacity) {
    if (capacity > a.length) {
      a = Arrays.copyOf(a, Math.max(capacity, a.length * 2));
    }
  }

  public boolean add(int k) {
    ensureCapacity(size + 1);
    a[size++] = k;
    return true;
  }

  public int size() {
    return size;
  }

  public int[] toIntArray() {
    return Arrays.copyOf(a, size);
  }
}
