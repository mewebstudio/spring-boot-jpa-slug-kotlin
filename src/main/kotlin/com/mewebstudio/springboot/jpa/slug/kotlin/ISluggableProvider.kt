package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * Interface to be implemented by custom slug providers.
 *
 * A provider turns the base slug of an entity into its final slug. [EnableSlug] sets up one that appends a numeric
 * suffix until the slug is unique. Set another one with [SlugRegistry.setSluggableProvider].
 *
 * @see SlugRegistry
 * @since 0.1.9
 */
interface ISluggableProvider {
    /**
     * Generates a slug for the given entity using the provided base slug.
     *
     * Implementations may apply additional rules such as uniqueness checks or suffixes.
     *
     * @param entity The entity for which the slug is being generated, never a proxy or a wrapper.
     * @param slug   The base slug, already normalized by the [ISlugGenerator]. Implementations use it as it is.
     * @param compositeConstraintFields The values of the columns that form a unique constraint together with the slug,
     * by column name. With a constraint on `(locale, slug)`, that is for example `{"locale": "en"}`. The columns of
     * all constraints are merged, and empty values are left out.
     * @return The slug to assign to the entity. It must not be blank.
     * @since 0.1.9
     */
    fun generateSlug(
        entity: ISluggable,
        slug: String,
        compositeConstraintFields: Map<String, Any?> = emptyMap()
    ): String
}
