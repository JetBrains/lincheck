package org.signal.core.util.concurrent;

import java.util.concurrent.ExecutorService;

/** Hunt stub: only KeyValueStore's production constructor calls this; the tests pass their own executor. */
public final class SignalExecutors {
  private SignalExecutors() {}

  public static ExecutorService newCachedSingleThreadExecutor(String name, int priority) {
    throw new UnsupportedOperationException("hunt stub: SignalExecutors is not used by the tests");
  }
}
