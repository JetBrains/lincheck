// STUB, not upstream code (the-algorithm hunt): the real HnswIndexIOUtil (same package) (de)serializes the graph
// with Thrift-generated classes that are not published. HnswIndex calls it only from toDirectory and
// loadHnswIndex, which the tests never call; the signatures are those of the real class.
package com.twitter.ann.hnsw;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;

import com.google.common.collect.ImmutableList;

import org.apache.thrift.TException;

import com.twitter.ann.common.thriftjava.HnswInternalIndexMetadata;
import com.twitter.bijection.Injection;
import com.twitter.search.common.file.AbstractFile;

public final class HnswIndexIOUtil {
  private HnswIndexIOUtil() {
  }

  public static <T> void saveMetadata(HnswMeta<T> graphMeta, int efConstruction, int maxM, int numElements,
      Injection<T, byte[]> injection, OutputStream outputStream) throws IOException, TException {
    throw new UnsupportedOperationException("stub");
  }

  public static HnswInternalIndexMetadata loadMetadata(AbstractFile file) throws IOException, TException {
    throw new UnsupportedOperationException("stub");
  }

  public static <T> Map<HnswNode<T>, ImmutableList<T>> loadHnswGraph(AbstractFile file,
      Injection<T, byte[]> injection, int numElements) throws IOException, TException {
    throw new UnsupportedOperationException("stub");
  }

  public static <T> int saveHnswGraphEntries(Map<HnswNode<T>, ImmutableList<T>> graph,
      OutputStream outputStream, Injection<T, byte[]> injection) throws IOException, TException {
    throw new UnsupportedOperationException("stub");
  }
}
