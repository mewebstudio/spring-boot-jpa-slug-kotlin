/*
 * Keeps entities and providers of the time before ISluggable working. What the library still has to know about
 * ISlugSupport, ISlugProvider and SlugEntityView is here, except for the two accessors in SlugRegistry. All of it
 * will be removed in 1.0.0.
 */
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.kotlin

import org.hibernate.mapping.PersistentClass
import org.hibernate.mapping.Property
import kotlin.reflect.KMutableProperty0

/**
 * The former interface of custom slug providers. Providers that implement it keep working.
 *
 * Deprecated since 0.1.9, replaced by [ISluggableProvider]; will be removed in 1.0.0.
 */
@Deprecated(
    message = "Deprecated since 0.1.9, replaced by ISluggableProvider; will be removed in 1.0.0",
    replaceWith = ReplaceWith(
        "ISluggableProvider", "com.mewebstudio.springboot.jpa.slug.kotlin.ISluggableProvider"
    ),
    level = DeprecationLevel.WARNING
)
interface ISlugProvider {
    /**
     * Generates a slug for the given entity using the provided base slug.
     *
     * Implementations may apply additional rules such as uniqueness checks, suffixes, or normalization.
     *
     * @param entity The entity for which the slug is being generated, or the [SlugEntityView] of one that does not
     * implement [ISlugSupport].
     * @param slug   The base slug, already normalized by the [ISlugGenerator]. Implementations use it as it is.
     * @param compositeConstraintFields The values of the columns that form a unique constraint together with the slug,
     * by column name. The columns of all constraints are merged.
     * @return A valid and unique slug string to be assigned to the entity.
     */
    fun generateSlug(
        entity: ISlugSupport<*>,
        slug: String,
        compositeConstraintFields: Map<String, Any?> = emptyMap()
    ): String
}

/**
 * What a former [ISlugProvider] receives for an entity that does not implement [ISlugSupport]. The identifier and the
 * slug are the mapped ones of the entity. An [ISluggableProvider] receives the entity itself and never sees this class.
 *
 * Deprecated since 0.1.9, replaced by [ISluggableProvider], which receives the entity itself; will be removed in
 * 1.0.0.
 *
 * @property sluggable The entity itself.
 * @since 0.1.9
 */
@Deprecated(
    message = "Deprecated since 0.1.9, replaced by ISluggableProvider, which receives the entity itself; " +
        "will be removed in 1.0.0",
    level = DeprecationLevel.WARNING
)
class SlugEntityView internal constructor(internal val sluggable: ISluggable) : ISlugSupport<Any?> {
    /** Knows which properties hold the identifier and the slug. Any factory that has the entity class can tell. */
    private val mappings: SlugMappings by lazy { SlugMappings.anyWith(sluggable.javaClass) }

    /**
     * The entity itself, for providers that need more than its slug.
     *
     * @since 0.1.9
     */
    val entity: Any
        get() = sluggable

    /** The identifier of the [entity], or null if it does not have one yet. */
    override val id: Any?
        get() = mappings.idOf(sluggable)

    /** The value of the property marked with [Slug]. Setting it changes the [entity]. */
    override var slug: String?
        get() = mappings.slugOf(sluggable)
        set(value) = mappings.setSlug(sluggable, value)
}

/** The name that the property for the slug always had before [Slug]. */
private val FORMER_SLUG_PROPERTY: String = ISlugSupport<*>::slug.name

/**
 * Returns the name of the property that [ISlugSupport] makes an entity declare for its slug.
 *
 * @param type The entity class.
 * @return The name, or null if the class does not implement the interface.
 */
internal fun legacySlugPropertyOf(type: Class<*>): String? =
    FORMER_SLUG_PROPERTY.takeIf { ISlugSupport::class.java.isAssignableFrom(type) }

/**
 * Tells whether an entity type uses nothing but what was there before [ISluggable]. Such an entity worked, or was
 * ignored, in version 0.1.8, and must not be rejected before 1.0.0.
 *
 * @param type    The entity class. It implements [ISluggable] in some way.
 * @param sources Its slug sources.
 * @return True if it is an [ISluggable] only through [ISlugSupport], and has neither [Slug] nor [SlugSource].
 */
internal fun isFormerModel(type: Class<*>, sources: SlugSources): Boolean =
    isFormerOnly(type) && slugNamesIn(type).isEmpty() && (sources.isEmpty || sources.isLegacy)

/**
 * Tells whether nothing but [ISlugSupport] can make a type an [ISluggable].
 *
 * @param type A class or an interface.
 * @return True if neither the type itself, nor a superclass, nor another interface declares [ISluggable].
 */
private fun isFormerOnly(type: Class<*>): Boolean = type == ISlugSupport::class.java ||
    type != ISluggable::class.java &&
    (type.interfaces.asList() + listOfNotNull(type.superclass)).all(::isFormerOnly)

/**
 * Finds the property that [SlugAutoConfiguration.slugExists] searches if an entity does not implement [ISluggable]. In
 * version 0.1.8 that worked for every entity with a property of this name.
 *
 * @return The property, or null if there is no text property of that name with a column of its own.
 */
internal fun PersistentClass.findUnmanagedSlugProperty(): Property? = propertyClosure.firstOrNull {
    it.name == FORMER_SLUG_PROPERTY && it.singleColumn != null && it.type.returnedClass == String::class.java
}

/**
 * Gives access to the slug through [ISlugSupport]. Its accessors can do more than read and set a value.
 *
 * @param entity   An entity with a slug.
 * @param property The name of the property that holds the slug, or null if none is mapped to a column. The accessors
 * of the interface are the only way to the slug then.
 * @return The property of the entity, or null if its slug is not the one of the interface.
 */
internal fun legacySlugOf(entity: ISluggable, property: String?): KMutableProperty0<String?>? =
    if (entity is ISlugSupport<*> && (property == null || property == FORMER_SLUG_PROPERTY)) entity::slug else null

/**
 * A provider that a former one can tell among which rows a slug has to be unique. In version 0.1.8 the default provider
 * learned that from the constraint fields. A provider that replaced it could therefore pass on others than it had
 * received, for example none at all for slugs that are unique everywhere.
 */
internal interface FormerDefaultProvider : ISluggableProvider {
    /**
     * Generates a slug that is unique among certain rows, and within every unique constraint in any case.
     *
     * @param entity The entity.
     * @param slug   The base slug.
     * @param fields The values that these rows have, by column name. Null values and unknown names do not count.
     * @return The slug.
     */
    fun generateSlugWithin(entity: ISluggable, slug: String, fields: Map<String, Any?>): String
}

/**
 * Makes a former provider usable wherever a provider is needed now.
 *
 * @return The new form. A provider that has the new form underneath is unwrapped instead of wrapped again.
 */
internal fun ISlugProvider.toSluggableProvider(): ISluggableProvider =
    if (this is FormerProviderView) provider else FormerProviderAdapter(this)

/**
 * Hands a provider to code that still expects the former type.
 *
 * @return The former type. A provider that was set in the former form comes back as the same object.
 */
internal fun ISluggableProvider.toSlugProvider(): ISlugProvider =
    if (this is FormerProviderAdapter) provider else FormerProviderView(this)

/**
 * A former provider in the new form.
 *
 * @property provider The provider of the application.
 */
private class FormerProviderAdapter(val provider: ISlugProvider) : ISluggableProvider {
    /**
     * Asks the former provider. It can only deal with [ISlugSupport], so other entities are wrapped for it.
     *
     * @param entity                    The entity.
     * @param slug                      The base slug.
     * @param compositeConstraintFields The values of the constraint columns.
     * @return The slug of the former provider.
     */
    override fun generateSlug(
        entity: ISluggable,
        slug: String,
        compositeConstraintFields: Map<String, Any?>
    ): String = provider.generateSlug(
        entity as? ISlugSupport<*> ?: SlugEntityView(entity), slug, compositeConstraintFields
    )
}

/**
 * A provider in the former form. Former providers use it to call the one that they have replaced.
 *
 * @property provider The provider that does the work.
 */
private class FormerProviderView(val provider: ISluggableProvider) : ISlugProvider {
    /**
     * Asks the provider for the entity itself: a wrapper is removed.
     *
     * @param entity                    The entity, or the [SlugEntityView] of one.
     * @param slug                      The base slug.
     * @param compositeConstraintFields The values of the constraint columns, or the ones that the former provider wants
     * to have considered instead.
     * @return The slug of the provider.
     */
    override fun generateSlug(
        entity: ISlugSupport<*>,
        slug: String,
        compositeConstraintFields: Map<String, Any?>
    ): String {
        val sluggable = if (entity is SlugEntityView) entity.sluggable else entity
        return if (provider is FormerDefaultProvider) {
            provider.generateSlugWithin(sluggable, slug, compositeConstraintFields)
        } else {
            provider.generateSlug(sluggable, slug, compositeConstraintFields)
        }
    }
}
