// Stub of the JSR-305 annotation (com.google.code.findbugs:jsr305), needed only to compile TaskContextImplFixed.scala.
package javax.annotation.concurrent;

import java.lang.annotation.*;

@Documented
@Target({ElementType.FIELD, ElementType.METHOD})
@Retention(RetentionPolicy.CLASS)
public @interface GuardedBy {
    String value();
}
