package com.mewebstudio.springboot.jpa.slug.kotlin

/**
 * Registry for managing the global slug provider and cascade slug dependencies.
 */
object SlugRegistry {
    /**
     * Describes a dependent entity that needs its slug refreshed when an intermediate entity updates.
     *
     * @param fieldName The field name on the dependent entity that holds the reference to the intermediate entity.
     * @param entityName The JPQL entity name for the dependent entity.
     */
    data class CascadeDependency(
        val fieldName: String,
        val entityName: String
    ) {
        init {
            require(SAFE_IDENTIFIER.matches(fieldName)) { "Invalid field name for slug cascade: $fieldName" }
            require(SAFE_IDENTIFIER.matches(entityName)) { "Invalid entity name for slug cascade: $entityName" }
        }
    }

    /**
     * A registered dependency, and what is known about it. Not part of [CascadeDependency]: another property there
     * would change the methods that applications are compiled against.
     *
     * @property dependency     The dependency.
     * @property sourceProperty The property of the intermediate entity that the slug is built from. Null means that any
     * update of the intermediate entity can matter.
     */
    internal class CascadeSource(val dependency: CascadeDependency, val sourceProperty: String?)

    /** Generates the slugs of all entities in this JVM. Null until [EnableSlug] or the application has set it. */
    private var slugProvider: ISluggableProvider? = null

    /** The entities whose slugs depend on another one, by the class of that intermediate entity (e.g. `Category`). */
    private val cascadeDependents = mutableMapOf<Class<*>, MutableList<CascadeSource>>()

    /**
     * Sets the global slug provider to be used for generating slugs.
     *
     * @param provider The provider to set. If `null`, the slug provider will be unset.
     * @since 0.1.9
     */
    fun setSluggableProvider(provider: ISluggableProvider?) {
        slugProvider = provider
    }

    /**
     * Retrieves the global slug provider.
     *
     * @return The provider currently set. One that was set with [setSlugProvider] is returned in the new form.
     * @throws SlugOperationException if the slug provider has not been set.
     * @since 0.1.9
     */
    fun getSluggableProvider(): ISluggableProvider =
        slugProvider ?: throw SlugOperationException("ISluggableProvider not set")

    /**
     * Sets a former provider as the global slug provider.
     *
     * Deprecated since 0.1.9, replaced by [setSluggableProvider]; will be removed in 1.0.0.
     *
     * @param provider The provider to set. If `null`, the slug provider will be unset.
     */
    @Suppress("DEPRECATION")
    @Deprecated(
        message = "Deprecated since 0.1.9, replaced by setSluggableProvider; will be removed in 1.0.0",
        replaceWith = ReplaceWith("setSluggableProvider(provider)"),
        level = DeprecationLevel.WARNING
    )
    fun setSlugProvider(provider: ISlugProvider?) = setSluggableProvider(provider?.toSluggableProvider())

    /**
     * Retrieves the global slug provider in its former form.
     *
     * Deprecated since 0.1.9, replaced by [getSluggableProvider]; will be removed in 1.0.0.
     *
     * @return The object that was set with [setSlugProvider], or one that passes on to the provider currently set.
     * @throws SlugOperationException if the slug provider has not been set.
     */
    @Suppress("DEPRECATION")
    @Deprecated(
        message = "Deprecated since 0.1.9, replaced by getSluggableProvider; will be removed in 1.0.0",
        replaceWith = ReplaceWith("getSluggableProvider()"),
        level = DeprecationLevel.WARNING
    )
    fun getSlugProvider(): ISlugProvider = getSluggableProvider().toSlugProvider()

    /**
     * Registers a dependent entity that needs its slug refreshed when any property of an intermediate entity updates.
     *
     * @param intermediateClass The class of the intermediate entity (e.g. Category).
     * @param dep The [CascadeDependency] describing the dependent entity and its slug field.
     * @throws IllegalArgumentException if the field name or entity name in [dep] is
     * invalid according to JPA identifier rules.
     */
    fun registerCascadeDependent(intermediateClass: Class<*>, dep: CascadeDependency) =
        registerCascadeSource(intermediateClass, CascadeSource(dep, sourceProperty = null))

    /**
     * Registers a dependent entity that needs its slug refreshed when an intermediate entity updates.
     *
     * @param intermediateClass The class of the intermediate entity (e.g. Category).
     * @param source            The dependency together with the property of the intermediate entity that it is about.
     */
    internal fun registerCascadeSource(intermediateClass: Class<*>, source: CascadeSource) {
        cascadeDependents.getOrPut(intermediateClass) { mutableListOf() }.add(source)
    }

    /**
     * Retrieves the list of dependent entities that need their slugs refreshed when the specified intermediate entity
     * updates. That includes the ones that refer to a superclass of it.
     *
     * @param clazz The class of the intermediate entity (e.g. Category).
     * @return A list of [CascadeDependency] instances describing the dependent entities and their slug
     */
    fun getCascadeDependents(clazz: Class<*>): List<CascadeDependency> =
        getCascadeSources(clazz).map { it.dependency }

    /**
     * Retrieves what [getCascadeDependents] returns, together with what is known about each dependency.
     *
     * @param clazz The class of the intermediate entity (e.g. Category).
     * @return The dependencies.
     */
    internal fun getCascadeSources(clazz: Class<*>): List<CascadeSource> =
        generateSequence(clazz) { it.superclass }.flatMap { cascadeDependents[it].orEmpty() }.toList()

    /**
     * Clears all registered cascade dependents. This is primarily intended for testing purposes to reset the state of
     * the registry.
     */
    fun clearCascadeDependents() {
        cascadeDependents.clear()
    }
}
