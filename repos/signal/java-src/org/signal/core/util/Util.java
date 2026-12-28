package org.signal.core.util;

/** Hunt stub of core/util's Util (an Android class): only toIntExact, copied verbatim (Util.java:434-439). */
public final class Util {
  private Util() {}

  public static int toIntExact(long value) {
    if ((int)value != value) {
      throw new ArithmeticException("integer overflow");
    }
    return (int)value;
  }
}
