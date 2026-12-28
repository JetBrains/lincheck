// STUB, not upstream code (the-algorithm hunt): a no-op stand-in for com.twitter.logging.Logger (util-logging),
// which HnswIndex uses only for debug messages.
package com.twitter.logging;

public class Logger {
  public static Logger get(Class<?> c) {
    return new Logger();
  }

  public void debug(String message) {
  }
}
