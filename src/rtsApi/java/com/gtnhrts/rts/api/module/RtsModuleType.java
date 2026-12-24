package com.gtnhrts.rts.api.module;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RtsModuleType {

    String id();

    String version();

    boolean required() default false;

    boolean defaultEnabled() default false;

    String[] requires() default {};

    String[] optionalMods() default {};
}
