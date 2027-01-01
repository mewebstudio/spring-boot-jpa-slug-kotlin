package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * The former name of [SlugSource], with the same parameters and the same meaning. An entity can use only one of them.
 *
 * Deprecated since 0.1.9, replaced by [SlugSource]; will be removed in 1.0.0.
 *
 * @property fields    On a class: the names of the properties, or dot-notation paths into related entities. Has no
 * effect on a property.
 * @property separator On a class: put between the values of the [fields].
 */
@Deprecated(
    message = "Deprecated since 0.1.9, replaced by @SlugSource; will be removed in 1.0.0",
    replaceWith = ReplaceWith("SlugSource", "com.mewebstudio.springboot.jpa.slug.kotlin.SlugSource"),
    level = DeprecationLevel.WARNING
)
@Target(AnnotationTarget.FIELD, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class SlugField(
    vararg val fields: String,
    val separator: String = " "
)
