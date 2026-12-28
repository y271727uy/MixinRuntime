package cn.ksmcbrigade.mr.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a Mixin class as allowed to target classes loaded by a parent ModuleClassLoader
 * (such as MC-BOOTSTRAP or PLUGIN layers), unless explicitly denied in
 * {@code config/mixinruntime/whitelist.json}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface CrossLayer {
}
