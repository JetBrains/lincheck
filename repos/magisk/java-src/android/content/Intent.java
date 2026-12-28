// STUB, not upstream: the part of the Android/libsu API that RootUtils.kt compiles against; no behaviour.
package android.content;

public class Intent {
    private ComponentName component;
    public Intent() {}
    public Intent setComponent(ComponentName component) { this.component = component; return this; }
    public ComponentName getComponent() { return component; }
}
