package org.pdown.gui;

/**
 * HUNT STUB, not upstream code. The real org.pdown.gui.DownApplication is the JavaFX application class
 * (javafx.application.Application, Stage, WebView, the system tray). SniffIntercept refers to it only on its
 * download branch (afterResponse, SniffIntercept.java:133: DownApplication.INSTANCE.loadUri(uri, false)), which the
 * tests never reach; the tests call SniffIntercept.beforeRequest only.
 */
public class DownApplication {

  public static DownApplication INSTANCE;

  public void loadUri(String uri, boolean isTray) {
    throw new UnsupportedOperationException("hunt stub: the JavaFX window is not available");
  }
}
