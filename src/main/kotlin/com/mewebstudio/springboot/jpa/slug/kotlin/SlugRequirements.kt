/*
 * Checks at start-up that entities have all they need to get slugs. Without these checks they would simply never get
 * one.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.hibernate.jpa.event.spi.CallbackType
import org.hibernate.mapping.PersistentClass
import org.hibernate.mapping.Property
import org.hibernate.resource.beans.container.spi.BeanContainer
import org.hibernate.resource.beans.spi.BeanInstanceProducer
import org.hibernate.resource.beans.spi.ManagedBean
import org.hibernate.resource.beans.spi.ManagedBeanRegistry
import java.lang.reflect.Modifier

/**
 * Checks the setup of entities: [ISluggable], a property for the slug, and [SlugListener].
 *
 * An entity of the current model is rejected if a piece is missing. One of the former model, see [isFormerModel], only
 * causes a warning: it started with version 0.1.8, so it has to start now.
 */
internal object SlugRequirements {
    /** Reports entities that start, but do not get all the slugs that one could expect. */
    private val logger: Log = LogFactory.getLog(SlugRequirements::class.java)

    /** The callbacks that [SlugListener] needs: one for new entities, one for changed ones. */
    private val slugCallbacks: Set<CallbackType> = setOf(CallbackType.PRE_PERSIST, CallbackType.PRE_UPDATE)

    /**
     * The packages of listeners that the application did not write, and that therefore cannot call [SlugListener]. The
     * most common one is `AuditingEntityListener` of Spring Data. This is the only place that lists them.
     */
    private val frameworkPackages: List<String> = listOf("org.springframework.", "org.hibernate.", "jakarta.", "javax.")

    /**
     * Checks an entity type. One that uses nothing of the library passes.
     *
     * Nothing is ever saved as an instance of an abstract entity, so its subclasses can provide what is missing.
     *
     * @param entity           The mapping model of the entity type.
     * @param slugProperty     Its property for the slug, or null if there is none.
     * @param callbacksEnabled Whether Hibernate calls entity listeners at all.
     * @return Whether anything can generate slugs when an entity of this type is saved.
     * @throws SlugOperationException if a piece is missing that the current model needs, or if the entity declares its
     * slug sources in contradictory ways.
     */
    fun check(entity: PersistentClass, slugProperty: Property?, callbacksEnabled: Boolean): Boolean {
        val type = entity.mappedClass ?: return false
        val sources = SlugSources.of(type)
        val isAbstract = Modifier.isAbstract(type.modifiers)
        if (!ISluggable::class.java.isAssignableFrom(type)) {
            if (slugProperty == null && sources.isEmpty) return false
            if (slugProperty != null || !sources.isLegacy) {
                throw SlugOperationException(
                    "${type.name} uses @Slug or @SlugSource, but does not implement ISluggable: " +
                        "add the interface to the class"
                )
            }
            if (!isAbstract) {
                logger.warn(
                    "${type.name} uses the deprecated @SlugField, but implements neither ISluggable nor " +
                        "ISlugSupport. As in 0.1.8, no slug is generated for it. 1.0.0 will reject it: implement " +
                        "ISluggable and mark the property for the slug with @Slug, or remove @SlugField"
                )
            }
            return false
        }
        if (isAbstract) return false

        val isFormer = isFormerModel(type, sources)
        if (slugProperty == null && !isFormer) {
            throw SlugOperationException(
                "${type.name} implements ISluggable, but has no property for the slug: mark one with @Slug"
            )
        }
        if (slugProperty?.isReadOnly == true && !isFormer) {
            throw SlugOperationException("${neverStored(type, slugProperty)}. Remove one of the two")
        }
        val hasListener = checkListener(entity, isFormer, callbacksEnabled)
        if (slugProperty?.isReadOnly == true && hasListener) {
            logger.warn(
                "${neverStored(type, slugProperty)}. As in 0.1.8, slugs are generated for it, but exist only in " +
                    "memory. 1.0.0 will reject it: remove one of the two"
            )
        }
        if (slugProperty == null && hasListener && !sources.isEmpty) {
            logger.warn(
                "${type.name} implements the deprecated ISlugSupport, but its slug is not a persistent property with " +
                    "a column of its own. As in 0.1.8, its slugs are generated without checking that they are " +
                    "unique. 1.0.0 will reject it: implement ISluggable and mark the persistent property with @Slug"
            )
        }
        return hasListener
    }

    /** Whether Hibernate writes the property neither on insert nor on update. */
    private val Property.isReadOnly: Boolean
        get() = !isInsertable && !value.hasAnyUpdatableColumns()

    /**
     * Describes a slug that Hibernate only reads.
     *
     * @param type         The entity class.
     * @param slugProperty Its property for the slug.
     * @return The first sentence of the message, without the full stop.
     */
    private fun neverStored(type: Class<*>, slugProperty: Property): String =
        "The slug of ${type.name} would never be stored: its property '${slugProperty.name}' is mapped with " +
            "insertable = false and updatable = false"

    /**
     * Checks that something generates the slugs of an entity.
     *
     * Another listener of the application can do so by calling a [SlugListener] of its own. Nothing shows whether it
     * does, so it is accepted with a warning. Listeners of frameworks cannot, so they are ignored.
     *
     * @param entity           The mapping model of the entity type.
     * @param isFormer         Whether the entity must not be rejected.
     * @param callbacksEnabled Whether Hibernate calls entity listeners at all.
     * @return True if [SlugListener] or another listener of the application is called when such an entity is saved.
     * @throws SlugOperationException if there is none.
     */
    private fun checkListener(entity: PersistentClass, isFormer: Boolean, callbacksEnabled: Boolean): Boolean {
        val name = entity.mappedClass.name
        val listeners = if (callbacksEnabled) entity.slugCallbackListeners() else emptyList()
        val missing = slugCallbacks -
            listeners.filter { (_, type) -> type == SlugListener::class.java }.map { it.first }.toSet()
        if (missing.isEmpty()) return true

        val problem = if (callbacksEnabled) {
            "SlugListener is not registered for it"
        } else {
            "hibernate.jpa_callbacks.enabled is false, so Hibernate does not call SlugListener"
        }
        val remedy = if (callbacksEnabled) {
            "add @EntityListeners(SlugListener::class) to the class"
        } else {
            "remove that setting"
        }
        when {
            missing != slugCallbacks -> logger.warn(
                "SlugListener is registered for $name, but not for $missing, so nothing generates its slug at that " +
                    "point. If an orm.xml declares the listener, remove <pre-persist> and <pre-update> from its " +
                    "<entity-listener>: Hibernate 6 ignores the annotations of the listener otherwise"
            )

            listeners.isNotEmpty() -> logger.warn(
                "$name has a slug, but $problem, only ${listeners.map { it.second.name }.distinct()}. It gets a " +
                    "slug only if one of them calls SlugListener. To make that explicit, $remedy"
            )

            isFormer -> logger.warn(
                "$name implements the deprecated ISlugSupport, but $problem. As in 0.1.8, no slug is generated for " +
                    "it, and a slug that the application sets is kept. 1.0.0 will reject it: $remedy, or remove " +
                    "the interface if the application sets all slugs"
            )

            else -> throw SlugOperationException("$name implements ISluggable, but $problem: $remedy")
        }
        return listeners.isNotEmpty()
    }

    /**
     * Finds the listener classes that Hibernate calls for an entity at the time of [slugCallbacks], except for the ones
     * in [frameworkPackages].
     *
     * Hibernate has already resolved them from annotations, XML mappings and default listeners, with inheritance and
     * exclusions applied. That is the list it is going to call, so nothing has to be guessed from annotations.
     *
     * The definition of a callback does not reveal the listener class, but asks for a bean of that class.
     *
     * @return The listener classes, each with a callback that it is called for. Callback methods of the entity itself
     * are not included.
     */
    private fun PersistentClass.slugCallbackListeners(): List<Pair<CallbackType, Class<*>>> =
        callbackDefinitions.flatMap { definition ->
            val beans = BeanClassRecorder()
            val type = definition.createCallback(beans).callbackType
            val listeners = beans.requested.filter { listener -> frameworkPackages.none(listener.name::startsWith) }
            if (type in slugCallbacks) listeners.map { type to it } else emptyList()
        }
}

/** Remembers which beans it is asked for, and creates none: the real listeners must not be created twice. */
private class BeanClassRecorder : ManagedBeanRegistry {
    /** The classes of the beans. */
    val requested = mutableSetOf<Class<*>>()

    /**
     * Records a request.
     *
     * @param type The class of the bean.
     * @return A bean without an instance.
     */
    private fun <T> record(type: Class<T>): ManagedBean<T> {
        requested += type
        return object : ManagedBean<T> {
            /** @return The class of the bean. */
            override fun getBeanClass(): Class<T> = type

            /** @throws IllegalStateException always: there is no instance. */
            override fun getBeanInstance(): T = error("No instance of ${type.name} is available")
        }
    }

    /**
     * Records a request for a bean by its class.
     *
     * @param beanClass The class of the bean.
     * @return A bean without an instance.
     */
    override fun <T> getBean(beanClass: Class<T>): ManagedBean<T> = record(beanClass)

    /**
     * Records a request for a named bean.
     *
     * @param beanName     Not used.
     * @param beanContract The class of the bean.
     * @return A bean without an instance.
     */
    override fun <T> getBean(beanName: String, beanContract: Class<T>): ManagedBean<T> = record(beanContract)

    /**
     * Records a request for a bean by its class.
     *
     * @param beanClass                The class of the bean.
     * @param fallbackInstanceProducer Not used.
     * @return A bean without an instance.
     */
    override fun <T> getBean(beanClass: Class<T>, fallbackInstanceProducer: BeanInstanceProducer): ManagedBean<T> =
        record(beanClass)

    /**
     * Records a request for a named bean.
     *
     * @param beanName                 Not used.
     * @param beanContract             The class of the bean.
     * @param fallbackInstanceProducer Not used.
     * @return A bean without an instance.
     */
    override fun <T> getBean(
        beanName: String,
        beanContract: Class<T>,
        fallbackInstanceProducer: BeanInstanceProducer
    ): ManagedBean<T> = record(beanContract)

    /** @return Null: there is no container behind it. */
    override fun getBeanContainer(): BeanContainer? = null
}
