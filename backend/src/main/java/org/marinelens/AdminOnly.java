package org.marinelens;

import java.lang.annotation.*;

/** Authorization follows the resolved handler, never a raw URL prefix. */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
public @interface AdminOnly {}
