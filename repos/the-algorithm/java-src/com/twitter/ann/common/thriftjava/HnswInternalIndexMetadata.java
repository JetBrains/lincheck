// STUB, not upstream code (the-algorithm hunt): the real class is generated from a Thrift IDL; HnswIndex reads its
// fields only in loadHnswIndex, which the tests never call.
package com.twitter.ann.common.thriftjava;

import java.nio.ByteBuffer;

public class HnswInternalIndexMetadata {
  public int maxLevel;
  public ByteBuffer entryPoint;
  public int efConstruction;
  public int maxM;
  public int numElements;
}
