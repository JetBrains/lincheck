// STUB, not upstream code (the-algorithm hunt): the real class lives in an unpublished internal Twitter library.
// It is used only by code paths the tests never run (flushing/serialization, metrics, logging), see RESULT.md.
package com.twitter.search.common.util.io.flushable;

public class FlushInfo {
  public void addBooleanProperty(String name, boolean value) {
    throw new UnsupportedOperationException("stub");
  }

  public void addIntProperty(String name, int value) {
    throw new UnsupportedOperationException("stub");
  }

  public void addStringProperty(String name, String value) {
    throw new UnsupportedOperationException("stub");
  }

  public boolean getBooleanProperty(String name) {
    throw new UnsupportedOperationException("stub");
  }

  public int getIntProperty(String name) {
    throw new UnsupportedOperationException("stub");
  }

  public String getStringProperty(String name) {
    throw new UnsupportedOperationException("stub");
  }

  public FlushInfo getSubProperties(String name) {
    throw new UnsupportedOperationException("stub");
  }

  public FlushInfo newSubProperties(String name) {
    throw new UnsupportedOperationException("stub");
  }
}
