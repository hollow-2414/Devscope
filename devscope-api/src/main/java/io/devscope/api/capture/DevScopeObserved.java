package io.devscope.api.capture;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Opt-in marker for recording synchronous Spring bean method boundaries via DevScope.
 * Proxy-based interception does not apply to self-invocation, final/private/static methods,
 * or non-Spring-managed instances.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface DevScopeObserved {

    /**
     * Optional explicit operation name override. Defaults to {@code SimpleClassName.methodName}.
     */
    String value() default "";
}
