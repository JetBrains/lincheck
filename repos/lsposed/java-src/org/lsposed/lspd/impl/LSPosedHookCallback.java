package org.lsposed.lspd.impl;

import java.lang.reflect.Executable;
import java.lang.reflect.Member;

/** Stub of core's LSPosedHookCallback: the fields XposedBridge.LegacyApiSupport copies (compile-only). */
public class LSPosedHookCallback<T extends Executable> {
    public Member method;
    public Object thisObject;
    public Object[] args;
    public Object result;
    public Throwable throwable;
    public boolean isSkipped;
}
