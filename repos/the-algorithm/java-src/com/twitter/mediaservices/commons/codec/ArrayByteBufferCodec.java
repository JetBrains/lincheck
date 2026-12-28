// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.mediaservices.commons.codec;

import java.nio.ByteBuffer;

public final class ArrayByteBufferCodec {
  private ArrayByteBufferCodec() {
  }

  public static byte[] decode(ByteBuffer buffer) {
    throw new UnsupportedOperationException("stub");
  }
}
