// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.search.common.util.io.flushable;

import java.io.IOException;

public interface Flushable {
  <T extends Flushable> Handler<T> getFlushHandler();

  abstract class Handler<T extends Flushable> {
    private final T objectToFlush;

    public Handler() {
      this.objectToFlush = null;
    }

    public Handler(T objectToFlush) {
      this.objectToFlush = objectToFlush;
    }

    public T getObjectToFlush() {
      return objectToFlush;
    }

    public void flush(FlushInfo flushInfo, DataSerializer out) throws IOException {
      doFlush(flushInfo, out);
    }

    public T load(FlushInfo flushInfo, DataDeserializer in) throws IOException {
      return doLoad(flushInfo, in);
    }

    protected abstract void doFlush(FlushInfo flushInfo, DataSerializer out) throws IOException;

    protected abstract T doLoad(FlushInfo flushInfo, DataDeserializer in) throws IOException;

    protected Clock getClock() {
      throw new UnsupportedOperationException("stub");
    }

    protected Timer getFlushTimerStats() {
      throw new UnsupportedOperationException("stub");
    }

    protected Timer getLoadTimerStats() {
      throw new UnsupportedOperationException("stub");
    }

    public interface Clock {
      long nowMillis();
    }

    public interface Timer {
      void timerIncrement(long millis);
    }
  }
}
