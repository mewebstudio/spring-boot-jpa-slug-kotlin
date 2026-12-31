package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * Marks an entity whose slug is managed by this library. It has no members, so it says nothing about the names of the
 * properties: [Slug] marks the one that holds the slug, and [SlugSource] says what the slug is built from.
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
 * Start-up fails if one of the pieces is missing: the interface, the [SlugListener] or the property for the slug. An
 * abstract entity can leave the last two to its subclasses. If the application has registered another
 * listener of its own, which can call [SlugListener], there is only a warning.
 *
 * @see Slug
 * @see SlugSource
 * @see SlugListener
 * @since 0.1.9
 */
interface ISluggable
