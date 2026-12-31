package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * Marks a property of an entity, or names several of them on its class, as the source for slug generation.
 *
 * **Property-level:**
 * ```kotlin
 * @SlugSource
 * var title: String? = null
 * ```
 * The value of the property is used as the slug source.
 *
 * **Class-level (multi-field):**
 * ```kotlin
 * @SlugSource("title", "description")
 * class Article : ISluggable { ... }
 * ```
 * The listed field values are joined with [separator] before slug generation.
 *
 * **Dot-notation (related entity field):**
 * ```kotlin
 * @SlugSource("category.title", "title")
 * class Article : ISluggable { ... }
 * ```
 * Traverses the object graph via reflection/getters. Null intermediate values skip that path.
 *
 * When both a class-level and a property-level `@SlugSource` are present, class-level takes priority.
 *
 * The entity has to implement [ISluggable]. The slug itself is in the property marked with [Slug].
 *
 * @property fields    On a class: the names of the properties, or dot-notation paths into related entities. Has no
 * effect on a property.
 * @property separator On a class: put between the values of the [fields].
 * @since 0.1.9
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class SlugSource(
    vararg val fields: String,
    val separator: String = " "
)
