package com.liskovsoft.sharedutils.helpers;

/**
 * HUNT STUB of SharedModules' Helpers: DataSpec calls setField only from applyRangeQuery(), which is private and never called
 * (its call in the constructor is commented out, DataSpec.java:302).
 */
public final class Helpers {
  private Helpers() {}

  public static void setField(Object target, String name, Object value) {
    throw new UnsupportedOperationException("HUNT STUB: not reached");
  }
}
