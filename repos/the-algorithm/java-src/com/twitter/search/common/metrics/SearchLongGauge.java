// STUB, not upstream code (the-algorithm hunt): the real class is an exported metric of an unpublished internal
// Twitter library. IntBlockPool only sets and reads it for statistics (and locks the static instance in
// Pool's constructor), so a plain value holder keeps the tested code's behaviour.
package com.twitter.search.common.metrics;

public class SearchLongGauge {
  private long value;

  public static SearchLongGauge export(String name) {
    return new SearchLongGauge();
  }

  public long get() {
    return value;
  }

  public void set(long value) {
    this.value = value;
  }
}
