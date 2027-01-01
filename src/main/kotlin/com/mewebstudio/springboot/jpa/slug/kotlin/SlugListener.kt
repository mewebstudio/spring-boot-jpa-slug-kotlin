package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.hibernate.Hibernate
import org.hibernate.engine.spi.SessionImplementor
import org.springframework.beans.factory.ObjectProvider
import org.springframework.orm.jpa.SharedEntityManagerCreator
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.time.temporal.TemporalAccessor
import java.util.UUID

/**
 * JPA entity listener for generating and updating slugs on entities that implement [ISluggable].
 *
 * Supports two slug source modes (evaluated in priority order):
 * 1. Class-level `@SlugSource("f1", "f2")` — joins multiple property values (dot-notation supported).
 * 2. Property-level `@SlugSource` — uses the value of one property.
 *
 * A slug is regenerated only when the slug source value changes, and only if it was generated from the previous value.
 * A slug assigned by the application is kept, see [handle].
 *
 * Hibernate asks Spring to create this class, and Spring passes the constructor argument. That happens while the
 * [EntityManagerFactory] is still being built, so the argument is a handle that resolves the factory later: asking for
 * the factory itself at that point is a circular reference.
 *
 * @param entityManagerFactory Provides the [EntityManagerFactory] once it is needed.
 * @see ISluggable
 * @see Slug
 * @see SlugSource
 * @see SlugUtil
 * @see SlugRegistry
 * @see SlugOperationException
 */
class SlugListener(entityManagerFactory: ObjectProvider<EntityManagerFactory>) {
    /** The factory and what belongs to it. Resolved on first use, never during start-up. */
    private val jpa: Jpa by lazy { Jpa(entityManagerFactory.require()) }

    /**
     * The factory of the application, and the entity manager that takes part in the current transaction. The listener
     * owns neither and must not close them.
     *
     * @property factory The factory.
     */
    private class Jpa(val factory: EntityManagerFactory) {
        /** Used to find out what is stored for an updated entity. */
        val entityManager: EntityManager = SharedEntityManagerCreator.createSharedEntityManager(factory)
    }

    /**
     * Handles the slug generation and update logic for entities that implement [ISluggable]. This method is invoked
     * before persisting or updating an entity. Other entities are ignored.
     *
     * An empty slug is always generated. A slug that is already set is regenerated only when the slug source changed
     * and the slug was generated from the previous source. Any other slug was chosen by the application, or its origin
     * is unknown; it is kept. The application can clear it to have it generated again.
     *
     * @param entity The entity instance being processed.
     * @throws SlugOperationException If slug generation fails or the generated slug is invalid.
     */
    @PrePersist
    @PreUpdate
    fun handle(entity: Any) {
        if (entity !is ISluggable) return

        try {
            val mappings = SlugMappings.of(jpa.factory)
            // An entity of the former model can have a slug that is not mapped to a column
            val column = mappings.find(entity.javaClass)?.column

            val sourceValue = findSlugFieldValue(entity)
            val slug = mappings.slugOf(entity)
            val transaction = SlugTransaction.current()
            // Hibernate also calls this method for flushes that it does not carry out in the end.
            val isUnwritten = column != null && transaction?.isGenerated(entity, column, slug) == true
            // The application can discard an insert, and save the entity again later.
            val isMissing = slug.isNullOrBlank() ||
                column != null && transaction?.isDiscarded(entity, column, slug) == true
            val isGenerated = !sourceValue.isNullOrBlank() &&
                (isMissing || isSlugOutdated(entity, slug, sourceValue, isUnwritten, mappings))
            if (isGenerated) {
                mappings.setSlug(entity, generateSlug(entity, sourceValue, mappings))
            }
            if (column != null) transaction?.reserve(entity, mappings, isGenerated || isUnwritten)
        } catch (e: Exception) {
            throw SlugOperationException("SlugListener failed: ${e.message}", e)
        }
    }

    /**
     * Checks if the slug of an entity still is the one generated from the previous source, while the source has moved
     * on. A slug that the application changed in this update is never outdated.
     *
     * @param entity         The entity instance being processed.
     * @param slug           The current slug of the entity.
     * @param newSourceValue The new slug source value derived from the entity's annotated fields.
     * @param isUnwritten    Whether the library generated the slug, but it has not been written yet.
     * @param mappings       The slug mappings of the entity manager.
     * @return True if the current slug belongs to a previous source value, false if it has to be kept.
     */
    private fun isSlugOutdated(
        entity: ISluggable,
        slug: String,
        newSourceValue: String,
        isUnwritten: Boolean,
        mappings: SlugMappings
    ): Boolean {
        if (isGeneratedFrom(slug, newSourceValue)) return false
        if (isUnwritten) return true

        // Related entities can change in the same flush, so the previous source needs their last written state, too.
        val session = jpa.entityManager.takeIf { it.contains(entity) }?.unwrap(SessionImplementor::class.java)
        val stored = findStoredState(entity, session, mappings) ?: return false
        // The stored copy has no slug if it is not mapped to a column, so there is nothing to compare
        val isStoredSlug = mappings.find(entity.javaClass) == null || slug == mappings.slugOf(stored)
        return isStoredSlug && isGeneratedFromPrevious(slug, stored) { session?.lastWrittenState(it) ?: it }
    }

    /**
     * Returns a separate instance that carries the entity's last written state.
     *
     * An entity that the current transactional [EntityManager] does not manage is either about to be persisted or
     * belongs to an application-managed [EntityManager]. The database tells the two apart, unless there is no id yet.
     *
     * @param entity   The entity instance being processed.
     * @param session  The session that manages the entity, or null if the current one does not.
     * @param mappings The slug mappings of the entity manager.
     * @return The instance, or null if the entity is new or its stored state is unknown.
     */
    private fun findStoredState(
        entity: ISluggable,
        session: SessionImplementor?,
        mappings: SlugMappings
    ): ISluggable? {
        if (session != null) return session.lastWrittenState(entity) as ISluggable?
        val id = mappings.idOf(entity) ?: return null
        return jpa.entityManager.find(entity.javaClass, id)
    }

    /** Reads slug sources and turns them into slugs. This needs no entity manager, so the cascade uses it, too. */
    companion object {
        /** Reports slug sources that cannot be used. */
        private val logger: Log = LogFactory.getLog(SlugListener::class.java)

        /**
         * Resolves the slug source string from an entity.
         *
         * Priority:
         * 1. Class-level `@SlugSource("f1", "f2")` — joins resolved property values.
         * 2. Property-level `@SlugSource` — returns the value of that property.
         *
         * @param entity The entity from which to resolve the slug source.
         * @return The resolved slug source string, or null if not found.
         */
        fun findSlugFieldValue(entity: Any): String? = findSlugFieldValue(entity) { it }

        /**
         * Resolves the slug source string like the public function, but reads every object on the way through a view. A
         * view that returns the previous state of changed entities yields the previous slug source.
         *
         * @param entity The entity from which to resolve the slug source. A lazy proxy is loaded.
         * @param view   Returns the instance to read instead of the one that it receives.
         * @return The resolved slug source string, or null if there is none.
         * @throws SlugOperationException if a source does not exist, cannot be read, or is declared in contradictory
         * ways.
         */
        internal fun findSlugFieldValue(entity: Any, view: (Any) -> Any): String? {
            val target = withoutProxy(entity)
            val sources = SlugSources.of(target.javaClass)
            if (sources.paths.isNotEmpty()) {
                return sources.paths
                    .mapNotNull { resolveFieldByPath(target, it, view) }
                    .filter { it.isNotBlank() }
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(sources.separator)
            }

            for (field in sources.fields) {
                field.isAccessible = true
                try {
                    val value = toSlugText(field.get(target), field.name)
                    if (!value.isNullOrBlank()) return value
                } catch (e: IllegalAccessException) {
                    throw SlugOperationException("Unable to access slug source: ${field.name}", e)
                }
            }
            return null
        }

        /**
         * Generates a unique slug with the generator and the provider of the application.
         *
         * @param entity      The entity that is going to have the slug.
         * @param sourceValue The text to build it from.
         * @param mappings    The slug mappings of its entity manager.
         * @return The slug. It is not blank.
         * @throws SlugOperationException if the generator or the provider returns nothing usable.
         */
        internal fun generateSlug(entity: ISluggable, sourceValue: String, mappings: SlugMappings): String {
            val base = SlugUtil.generate(sourceValue)
            if (base.isNullOrBlank()) {
                throw SlugOperationException("Generated base slug is null or blank for value: $sourceValue")
            }

            val slug = SlugRegistry.getSluggableProvider()
                .generateSlug(entity, base, mappings.constraintFieldsOf(entity))
            if (slug.isBlank()) {
                throw SlugOperationException("Generated slug is blank for base: $base")
            }
            return slug
        }

        /**
         * Returns the entity behind a lazy proxy, and loads it if necessary. A proxy has neither the values of the
         * fields nor the annotations of the entity class.
         *
         * @param obj An entity, a proxy, or any other object.
         * @return The entity. Other objects are returned as they are.
         */
        private fun withoutProxy(obj: Any): Any {
            Hibernate.initialize(obj)
            return Hibernate.unproxy(obj)
        }

        /**
         * Tells whether a slug is what the library generates for a source value: the plain slug, or the slug with one
         * of the numeric suffixes that make it unique. Everything else was chosen by the application.
         *
         * @param slug        The slug to check.
         * @param sourceValue The source value that it may stem from.
         * @return True if it does.
         */
        internal fun isGeneratedFrom(slug: String, sourceValue: String?): Boolean {
            val base = SlugUtil.generate(sourceValue)
            if (base.isNullOrBlank()) return false
            if (slug == base) return true
            val suffix = slug.removePrefix("$base-").toIntOrNull() ?: return false
            return suffix in 2..MAX_SLUG_ATTEMPTS + 1 && slug == "$base-$suffix"
        }

        /**
         * Tells whether a slug is what the library generated for the previous state of an entity.
         *
         * @param slug   The slug to check.
         * @param stored The previous state of the entity.
         * @param view   Returns the previous state of related entities, see [findSlugFieldValue].
         * @return True if it is. False if the previous source cannot be read: a slug of unknown origin is kept.
         */
        internal fun isGeneratedFromPrevious(slug: String, stored: Any, view: (Any) -> Any): Boolean =
            isGeneratedFrom(slug, findPreviousSource(stored, view))

        /**
         * Reads the slug source of the previous state of an entity.
         *
         * @param stored The previous state of the entity.
         * @param view   Returns the previous state of related entities, see [findSlugFieldValue].
         * @return The source, or null if it is empty or cannot be read. The latter is logged.
         */
        internal fun findPreviousSource(stored: Any, view: (Any) -> Any): String? = try {
            findSlugFieldValue(stored, view)
        } catch (e: SlugOperationException) {
            logger.warn("The slug of a ${stored.javaClass.name} is kept, because its previous source is unknown", e)
            null
        }

        /**
         * Resolves a dot-notation field path (e.g. `"category.title"`) on an entity via getter/field reflection.
         *
         * - If a segment (getter or field) does not exist on the class, throws [SlugOperationException].
         * - If a segment exists but its runtime value is `null`, returns `null` so the caller can skip this path.
         *
         * @param entity The root entity to start traversal from.
         * @param path   Dot-notation path such as `"title"` or `"category.name"`.
         * @return The resolved value as text, or `null` if an intermediate value is `null` at runtime.
         * @throws SlugOperationException if any segment is not found in the class hierarchy.
         */
        fun resolveFieldByPath(entity: Any, path: String): String? = resolveFieldByPath(entity, path) { it }

        /**
         * Resolves a path like the public function, but reads every object on the way through a view.
         *
         * @param entity The root entity to start traversal from.
         * @param path   Dot-notation path such as `"title"` or `"category.name"`.
         * @param view   Returns the instance to read instead of the one that it receives.
         * @return The resolved value as text, or null if there is none on the way.
         */
        private inline fun resolveFieldByPath(entity: Any, path: String, view: (Any) -> Any): String? {
            var current: Any = entity
            for (part in path.split(".")) {
                current = view(resolveSegment(current, part, path) ?: return null)
            }
            return toSlugText(current, path)
        }

        /**
         * Converts a slug source value to text: strings, characters, numbers, booleans, enums (by name), UUIDs and
         * `java.time` values.
         *
         * @param value The value.
         * @param path  The path that led to it, for the log.
         * @return The text, or null for no value. Anything else, such as an entity or a collection, has no usable text
         * form and is skipped with a warning.
         */
        private fun toSlugText(value: Any?, path: String): String? = when (value) {
            null -> null
            is BigDecimal -> value.toPlainString()
            is Enum<*> -> value.name
            is CharSequence, is Char, is Number, is Boolean, is UUID, is TemporalAccessor -> value.toString()
            else -> {
                logger.warn("Slug source '$path' is ignored: ${value.javaClass.name} is not supported as a slug source")
                null
            }
        }

        /**
         * Resolves a single path segment. Tries the Java-style getter first, then falls back to direct field access.
         *
         * @param source   The object to read from. It can be a lazy proxy.
         * @param name     The name of the property.
         * @param fullPath The path that the segment belongs to, for error messages.
         * @return The value, or null if the property has none.
         * @throws SlugOperationException if there is neither a getter nor a field of that name, or if reading it fails.
         */
        private fun resolveSegment(source: Any, name: String, fullPath: String): Any? {
            val obj = withoutProxy(source)
            val getterName = "get${name.replaceFirstChar { it.uppercase() }}"

            val getter = try {
                obj::class.java.getMethod(getterName)
            } catch (_: NoSuchMethodException) {
                null
            }

            if (getter != null) {
                return try {
                    getter.invoke(obj)
                } catch (e: InvocationTargetException) {
                    throw SlugOperationException(
                        "Slug source path '$fullPath': '$getterName' threw an exception on ${obj::class.java.simpleName}: ${e.cause?.message}",
                        e
                    )
                } catch (e: Exception) {
                    throw SlugOperationException(
                        "Slug source path '$fullPath': error invoking '$getterName' on ${obj::class.java.simpleName}: ${e.message}",
                        e
                    )
                }
            }

            // Fall back to direct field access
            val field = findFieldInHierarchy(obj::class.java, name)
                ?: throw SlugOperationException(
                    "Slug source path '$fullPath': property '$name' not found on ${obj::class.java.simpleName}"
                )

            field.isAccessible = true
            return try {
                field.get(obj)
            } catch (e: IllegalAccessException) {
                throw SlugOperationException(
                    "Slug source path '$fullPath': unable to access field '$name' on ${obj::class.java.simpleName}: ${e.message}",
                    e
                )
            }
        }

        /**
         * Finds a field with the given name in the class hierarchy of the specified class.
         *
         * @param clazz The class to start searching from.
         * @param name  The name of the field to find.
         * @return The [Field] if found, or null if not found in the class hierarchy.
         */
        internal fun findFieldInHierarchy(clazz: Class<*>, name: String): Field? {
            var c: Class<*>? = clazz
            while (c != null && c != Any::class.java) {
                try { return c.getDeclaredField(name) } catch (_: NoSuchFieldException) { }
                c = c.superclass
            }
            return null
        }
    }
}
