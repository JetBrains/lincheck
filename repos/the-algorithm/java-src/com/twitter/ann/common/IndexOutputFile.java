// STUB, not upstream code (the-algorithm hunt): the real class is Scala (ann/.../common/IndexOutputFile.scala) over
// HDFS/GCS file systems; HnswIndex uses it only in toDirectory, which the tests never call.
package com.twitter.ann.common;

import java.io.IOException;
import java.io.OutputStream;

public class IndexOutputFile {
  public IndexOutputFile createFile(String fileName) throws IOException {
    throw new UnsupportedOperationException("stub");
  }

  public OutputStream getOutputStream() throws IOException {
    throw new UnsupportedOperationException("stub");
  }
}
