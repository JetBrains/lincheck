// STUB written for the JMM hunt (not upstream code): the members of org.jetbrains:annotations' ApiStatus
// that the copied IntelliJ sources use (the annotations jar shipped with Lincheck, 23.0.0, has no Obsolete).
package org.jetbrains.annotations;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

public final class ApiStatus {
  private ApiStatus() {
  }

  @Documented
  @Retention(RetentionPolicy.CLASS)
  @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.PACKAGE})
  public @interface Experimental {
  }

  @Documented
  @Retention(RetentionPolicy.CLASS)
  @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.PACKAGE})
  public @interface Internal {
  }

  @Documented
  @Retention(RetentionPolicy.CLASS)
  @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.PACKAGE})
  public @interface Obsolete {
    String since() default "";
  }

  @Documented
  @Retention(RetentionPolicy.CLASS)
  @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.PACKAGE})
  public @interface ScheduledForRemoval {
    String inVersion() default "";
  }

  @Documented
  @Retention(RetentionPolicy.CLASS)
  @Target({ElementType.TYPE})
  public @interface NonExtendable {
  }
}
