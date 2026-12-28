package de.robv.android.xposed;

import java.lang.reflect.Executable;
import java.lang.reflect.Member;

/** Stub of core's XC_MethodHook: the members XposedBridge uses (compile-only). */
public abstract class XC_MethodHook {
    public final int priority = 50;

    protected void beforeHookedMethod(MethodHookParam<?> param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam<?> param) throws Throwable {
    }

    public static final class MethodHookParam<T extends Executable> {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object result = null;
        public Throwable throwable = null;
        public boolean returnEarly = false;

        public MethodHookParam() {
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
        }
    }

    public class Unhook {
        public Unhook(Member hookMethod) {
        }
    }
}
