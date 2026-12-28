// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.search.common.util.io.flushable;

import java.io.IOException;

public class DataSerializer {
  public void writeIntArray(int[] array) throws IOException {
    throw new UnsupportedOperationException("stub");
  }

  public void writeIntArray2D(int[][] array, int length) throws IOException {
    throw new UnsupportedOperationException("stub");
  }
}
