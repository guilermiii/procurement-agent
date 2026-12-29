package com.portfolio.procurement.rules;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Purely descriptive living-documentation annotation linking Java classes or methods to canonical
 * business rules ({@code RN-00}..{@code RN-27}).
 *
 * <p>No executable domain logic may ever depend on this annotation via reflection or AOP.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Repeatable(BusinessRules.class)
public @interface BusinessRule {

    /** Canonical rule identifier matching {@code ^RN-\d{2}(\.\d+)?$}. */
    String id();

    /** Concise Portuguese rule title. */
    String title();

    /** Execution phase or governance domain (e.g. {@code PRE_QUOTE}, {@code DOA_LOCKS}). */
    String phase();

    /** Concise single-line deterministic summary of the rule. */
    String summary();

    /** Rule/error codes emitted or enforced by this annotated element. */
    RuleCode[] codes() default {};
}
