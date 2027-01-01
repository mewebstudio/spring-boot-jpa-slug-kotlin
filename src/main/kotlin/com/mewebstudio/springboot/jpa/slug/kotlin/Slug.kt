package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * Marks the property that holds the slug of an entity. The property can have any name:
 *
 * ```kotlin
 * @Entity
 * @EntityListeners(SlugListener::class)
 * class Article(
 *     @SlugSource
 *     var title: String = ""
 * ) : ISluggable {
 *     @Id
 *     @GeneratedValue
 *     var id: Long? = null
 *
 *     @Slug
 *     @Column(unique = true)
 *     var permalink: String? = null
 * }
 * ```
 *
 * The entity has to implement [ISluggable].
 *
 * The property has to be a persistent [String] of the entity or of one of its superclasses, with a column of its own.
 * An entity, including its superclasses, can have only one. Anything else fails at start-up.
 *
 * [SlugSource] is the counterpart: it marks what a slug is built from.
 *
 * @since 0.1.9
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY_GETTER)
@Retention(AnnotationRetention.RUNTIME)
annotation class Slug
