// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.search.common.file;

public abstract class AbstractFile {
  public abstract AbstractFile getChild(String name);
}
