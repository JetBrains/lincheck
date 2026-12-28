// Hunt stub (compile-only): lint annotation.
package android.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.CLASS)
public @interface SuppressLint {
    String[] value();
}
