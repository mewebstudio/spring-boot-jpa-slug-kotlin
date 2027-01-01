package com.mewebstudio.springboot.jpa.slug.kotlin

import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Field

/**
 * What the slugs of an entity type are built from. The [paths] of the class take priority over the [fields].
 *
 * @property paths     The names of properties and the paths into related entities that the class lists.
 * @property separator Put between the values of the [paths].
 * @property fields    The fields that are annotated themselves, those of the class before those of its superclasses.
 * @property isLegacy  Whether the sources are declared with the annotation that [SlugSource] replaces.
 */
internal class SlugSources private constructor(
    val paths: List<String>,
    val separator: String,
    val fields: List<Field>,
    val isLegacy: Boolean
) {
    /** Whether the type declares no source at all. */
    val isEmpty: Boolean = paths.isEmpty() && fields.isEmpty()

    /** Reads the annotations. Nothing else in the library does. */
    companion object {
        /**
         * Reads the sources of a class: the annotation of the class itself, and those of all fields, inherited ones
         * included.
         *
         * @param type The entity class.
         * @return Its sources.
         * @throws SlugOperationException if the class mixes [SlugSource] with the annotation that it replaces.
         */
        fun of(type: Class<*>): SlugSources {
            val fields = generateSequence(type) { it.superclass }.flatMap { it.declaredFields.asSequence() }.toList()
            val elements: List<AnnotatedElement> = listOf(type) + fields
            val current = elements.mapNotNull { element -> element.source()?.let { element to it } }.toMap()
            val legacy = elements.mapNotNull { element -> element.legacySource()?.let { element to it } }.toMap()
            if (current.isNotEmpty() && legacy.isNotEmpty()) {
                throw SlugOperationException(
                    "${type.name} uses both @SlugSource and the deprecated @SlugField: keep only @SlugSource"
                )
            }

            val sources = current + legacy
            val onClass = sources[type]
            return SlugSources(
                onClass?.fields.orEmpty().toList(),
                onClass?.separator.orEmpty(),
                fields.filter { it in sources },
                legacy.isNotEmpty()
            )
        }

        /**
         * Reads the annotation of a class or field.
         *
         * @return The annotation, or null if there is none.
         */
        private fun AnnotatedElement.source(): SlugSource? = getAnnotation(SlugSource::class.java)

        /**
         * Reads the former annotation of a class or field, which means the same as [SlugSource]. This is its only use;
         * it goes when the annotation is removed in 1.0.0.
         *
         * @return The equivalent [SlugSource], or null if there is none.
         */
        @Suppress("DEPRECATION")
        private fun AnnotatedElement.legacySource(): SlugSource? =
            getAnnotation(SlugField::class.java)?.let { SlugSource(*it.fields, separator = it.separator) }
    }
}
