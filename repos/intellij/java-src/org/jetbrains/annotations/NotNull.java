// STUB written for the JMM hunt (not upstream code): same shape as org.jetbrains:annotations' @NotNull,
// so that the unmodified IntelliJ sources compile without the annotations jar.
package org.jetbrains.annotations;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.LOCAL_VARIABLE, ElementType.TYPE_USE})
public @interface NotNull {
  String value() default "";

  Class<? extends Exception> exception() default Exception.class;
}
