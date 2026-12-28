/*
 * HUNT STUB, not upstream code. Minimal no-op replacement of org.jkiss.dbeaver.Log
 * (the real logger pulls in about 600 classes of the Eclipse-based model). Only the methods the tested
 * classes call; messages are dropped.
 */
package org.jkiss.dbeaver;

public class Log {
    private final String name;

    private Log(String name) {
        this.name = name;
    }

    public static Log getLog(Class<?> forClass) {
        return new Log(forClass.getName());
    }

    public static Log getLog(String name) {
        return new Log(name);
    }

    public String getName() {
        return name;
    }

    public boolean isDebugEnabled() {
        return false;
    }

    public void trace(Object message) {
    }

    public void debug(Object message) {
    }

    public void debug(Object message, Throwable t) {
    }

    public void info(Object message) {
    }

    public void warn(Object message) {
    }

    public void warn(Object message, Throwable t) {
    }

    public void error(Object message) {
    }

    public void error(Object message, Throwable t) {
    }
}
