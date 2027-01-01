/*
 * Decides which property of an entity holds its slug, and rejects entities whose choice cannot work.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import org.hibernate.mapping.Column
import org.hibernate.mapping.Component
import org.hibernate.mapping.PersistentClass
import org.hibernate.mapping.Property
import java.beans.Introspector
import org.hibernate.mapping.Collection as CollectionValue

/**
 * Finds the property that holds the slug: the one marked with [Slug], otherwise the one of the former interface. This
 * is the only place that decides about it.
 *
 * @return The property, or null if there is none that is mapped to a column.
 * @throws SlugOperationException if [Slug] marks something that cannot hold the slug.
 */
internal fun PersistentClass.findSlugProperty(): Property? {
    val type = mappedClass ?: return null
    rejectSlugInEmbeddedObjects(type, propertyClosure + listOfNotNull(identifierProperty))

    val names = slugNamesIn(type)
    val legacyName = legacySlugPropertyOf(type)
    if (names.isEmpty()) {
        if (legacyName == null) return null
        return propertyClosure.firstOrNull { it.name == legacyName && it.singleColumn != null }
    }

    val name = names.singleOrNull()
        ?: throw SlugOperationException("${type.name} has more than one property marked with @Slug: ${names.sorted()}")
    val property = propertyClosure.firstOrNull { it.name == name && it.singleColumn != null }
        ?: throw SlugOperationException(
            "@Slug on '$name' of ${type.name} is not possible: " +
                "it is not a persistent property with a column of its own, or it is the identifier"
        )
    val valueType = property.type.returnedClass
    if (valueType != String::class.java) {
        throw SlugOperationException(
            "@Slug on '$name' of ${type.name} is not possible: it has to be a String, but is a ${valueType.name}"
        )
    }
    if (legacyName != null && name != legacyName && propertyClosure.any { it.name == legacyName }) {
        throw SlugOperationException(
            "${type.name} has two properties for its slug: '$name' is marked with @Slug, and '$legacyName' of " +
                "ISlugSupport is persistent as well"
        )
    }
    return property
}

/**
 * The column of a property, or null if there is none, or more than one. Something that the database computes with a
 * formula is not a column. This is the only safe way to ask: `Property.columns` fails if there is a formula.
 */
internal val Property.singleColumn: Column?
    get() = selectables.singleOrNull() as? Column

/**
 * Finds the properties that are marked with [Slug]. Superclasses count whether they are mapped or not, and so do fields
 * and getters, whatever the access strategy is.
 *
 * @param type The class of an entity, or of an object embedded in one.
 * @return The names of the properties. A property that is marked twice, on its field and on its getter, is one
 * property.
 */
internal fun slugNamesIn(type: Class<*>): Set<String> = generateSequence(type) { it.superclass }
    .flatMap { declaring ->
        val fields = declaring.declaredFields.filter { it.isAnnotationPresent(Slug::class.java) }
        val getters = declaring.declaredMethods.filter { it.isAnnotationPresent(Slug::class.java) }
        fields.map { it.name } + getters.map { propertyNameOf(it.name) }
    }
    .toSet()

/**
 * Derives the name of a property from the one of its getter, in the way of JavaBeans and Hibernate.
 *
 * @param getter The name of the method.
 * @return The name of the property.
 */
private fun propertyNameOf(getter: String): String =
    Introspector.decapitalize(getter.removePrefix("get").removePrefix("is"))

/**
 * Rejects [Slug] in the embedded objects of an entity, at any depth. It would have no effect there, and nobody would
 * notice.
 *
 * @param entity     The entity class, for the message.
 * @param properties The properties to look into.
 * @throws SlugOperationException if the class of an embedded object marks a property with [Slug].
 */
private fun rejectSlugInEmbeddedObjects(entity: Class<*>, properties: List<Property>) {
    for (property in properties) {
        val value = property.value
        val component = (if (value is CollectionValue) value.element else value) as? Component ?: continue
        // With an @IdClass, Hibernate treats the entity itself as a component that holds the identifier
        if (component.isDynamic || component.componentClass == entity) continue
        val names = slugNamesIn(component.componentClass)
        if (names.isNotEmpty()) {
            throw SlugOperationException(
                "@Slug on $names of ${component.componentClass.name} is not possible: " +
                    "${entity.name} has to declare its slug itself, not in an embedded object"
            )
        }
        rejectSlugInEmbeddedObjects(entity, component.properties)
    }
}
