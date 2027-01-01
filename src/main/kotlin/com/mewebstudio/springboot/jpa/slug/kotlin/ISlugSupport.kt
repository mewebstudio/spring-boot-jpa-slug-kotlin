package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * The former interface of entities with a slug. It prescribes the names of the properties for the identifier and the
 * slug. Entities that implement it keep working.
 *
 * Deprecated since 0.1.9, replaced by [ISluggable] with [Slug]; will be removed in 1.0.0. To migrate an entity,
 * implement [ISluggable] instead, mark the `slug` property with [Slug], and remove `override` from both properties.
 *
 * @param ID the type of the entity's identifier (e.g., [Long], [String], [java.util.UUID])
 * @see ISluggable
 * @see Slug
 */
@Deprecated(
    message = "Deprecated since 0.1.9, replaced by ISluggable with @Slug; will be removed in 1.0.0",
    replaceWith = ReplaceWith("ISluggable", "com.mewebstudio.springboot.jpa.slug.kotlin.ISluggable"),
    level = DeprecationLevel.WARNING
)
interface ISlugSupport<ID> : ISluggable {
    /**
     * The unique identifier of the entity.
     *
     * @return the entity ID
     */
    val id: ID

    /**
     * The current slug value of the entity.
     *
     * @return the slug
     */
    var slug: String?
}
