// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.search.common.util.io.flushable;

import java.io.IOException;

public class DataDeserializer {
  public int[] readIntArray() throws IOException {
    throw new UnsupportedOperationException("stub");
  }

  public int[][] readIntArray2D() throws IOException {
    throw new UnsupportedOperationException("stub");
  }
}
