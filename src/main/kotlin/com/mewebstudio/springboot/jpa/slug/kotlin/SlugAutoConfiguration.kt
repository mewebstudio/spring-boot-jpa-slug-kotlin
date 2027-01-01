package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.annotation.PostConstruct
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FlushModeType
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import jakarta.persistence.metamodel.EntityType
import jakarta.persistence.metamodel.SingularAttribute
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.event.service.spi.EventListenerRegistry
import org.hibernate.event.spi.EventType
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.findAnnotationOnBean
import org.springframework.beans.factory.getBeanNamesForAnnotation
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Configuration
import org.springframework.orm.jpa.SharedEntityManagerCreator
import org.springframework.transaction.annotation.Transactional
import kotlin.reflect.KClass

/**
 * Autoconfiguration class for enabling slug generation in JPA entities.
 *
 * Imported by [EnableSlug], and active if JPA is on the classpath.
 *
 * Responsibilities:
 * - Registers the [ISlugGenerator] and the [ISluggableProvider] for unique slug generation.
 * - If [EnableSlug.cascade] is set: scans JPA entity metadata to build a cascade dependency map for dot-notation
 * `@SlugSource` paths, and registers [SlugCascadeListener] with Hibernate so that updating an intermediate entity (e.g.
 * `Category`) automatically refreshes the slug of dependent entities (e.g. `Article`).
 *
 * The library does not define an [EntityManagerFactory], the application does. So the constructor asks for a handle to
 * it, and resolves it at once: this configuration cannot do anything without it.
 *
 * @property context           The context in which the bean with [EnableSlug] is looked up.
 * @param entityManagerFactory Provides the factory whose entities get slugs. Hibernate has to be behind it. The name of
 * the parameter matters: Spring compares it with the names of the beans if there are several and none is primary.
 * @throws SlugOperationException if the application has no [EntityManagerFactory], or several of which none is
 * the obvious one.
 * @see EnableSlug
 * @see ISlugGenerator
 * @see ISluggable
 * @see Slug
 * @see SlugRegistry
 */
@Configuration
@ConditionalOnClass(EntityManager::class)
class SlugAutoConfiguration(
    private val context: ApplicationContext,
    entityManagerFactory: ObjectProvider<EntityManagerFactory>
) {
    /** The factory whose entities get slugs. */
    private val entityManagerFactory: EntityManagerFactory = entityManagerFactory.require()

    /**
     * Takes part in the transaction of the caller, so that a check for existing slugs sees what the caller has written.
     */
    private val entityManager: EntityManager =
        SharedEntityManagerCreator.createSharedEntityManager(this.entityManagerFactory)

    /** How the entities of the factory map their slugs. Not needed, and not read, unless slug support is enabled. */
    private val mappings: SlugMappings by lazy { SlugMappings.of(this.entityManagerFactory) }

    /**
     * Puts the generator and the provider in place and registers the Hibernate listeners. Does nothing unless a bean
     * carries [EnableSlug].
     *
     * Spring calls this once, before the application can save anything.
     *
     * @throws SlugOperationException if Hibernate did not collect the slug mappings while it started.
     */
    @PostConstruct
    @Transactional
    fun configureSlugSupport() {
        val enableSlug = findEnableSlug() ?: return

        SlugUtil.setGenerator(enableSlug.generator.java.getDeclaredConstructor().newInstance())
        SlugRegistry.setSluggableProvider(UniqueSlugProvider())

        if (enableSlug.cascade) buildCascadeMap()
        registerListeners(enableSlug.cascade)
    }

    /** Appends a numeric suffix to the base slug until no other entity has it. */
    private inner class UniqueSlugProvider : FormerDefaultProvider {
        /**
         * Returns the first candidate that is neither stored nor reserved by an entity of the same transaction.
         *
         * @param entity                    The entity.
         * @param slug                      The base slug. It is used without a suffix if it is free.
         * @param compositeConstraintFields Not used: merged fields cannot tell which of them belong to the same
         * constraint. The constraints are read from the entity instead.
         * @return A slug that is unique within every constraint that includes it. If the slug is not mapped to a
         * column, that is the base slug.
         * @throws SlugOperationException if the base slug is blank, all suffixes are taken, or the database cannot be
         * asked.
         */
        override fun generateSlug(
            entity: ISluggable,
            slug: String,
            compositeConstraintFields: Map<String, Any?>
        ): String = firstFree(entity, slug, conditions = null)

        /**
         * Returns the first candidate that is also free among the rows with certain values.
         *
         * @param entity The entity.
         * @param slug   The base slug.
         * @param fields The values. The rows are not checked a second time if a unique constraint covers them already.
         * @return The slug.
         * @throws SlugOperationException in the same cases as [generateSlug].
         */
        override fun generateSlugWithin(entity: ISluggable, slug: String, fields: Map<String, Any?>): String {
            val mapping = mappings.find(entity.javaClass) ?: return firstFree(entity, slug, conditions = null)
            val conditions = conditionsOf(mapping, fields.filterValues { it != null })
            val isCovered = mappings.groupsOf(entity).any { conditions.entries.containsAll(it.values.entries) }
            return firstFree(entity, slug, conditions.takeUnless { isCovered })
        }

        /**
         * Adds numeric suffixes to the base slug until it is free.
         *
         * @param entity     The entity.
         * @param slug       The base slug.
         * @param conditions Values by column name. The slug has to be free among the rows with these values, too. Null
         * stands for no such rule.
         * @return The slug.
         * @throws SlugOperationException if there is none, or if the database cannot be asked.
         */
        private fun firstFree(entity: ISluggable, slug: String, conditions: Map<String, Any?>?): String {
            try {
                if (slug.isBlank()) throw SlugOperationException("Base slug cannot be blank")

                val groups = mappings.groupsOf(entity)
                if (groups.isEmpty()) return slug
                return (sequenceOf(slug) + (2..MAX_SLUG_ATTEMPTS + 1).asSequence().map { "$slug-$it" })
                    .filter { isFree(entity, it, groups) }
                    .firstOrNull { conditions == null || isFreeWithin(entity, it, conditions) }
                    ?: throw SlugOperationException(
                        "Unable to generate unique slug for: $slug, after $MAX_SLUG_ATTEMPTS attempts"
                    )
            } catch (e: Exception) {
                throw SlugOperationException("ISluggableProvider failed: ${e.message}", e)
            }
        }

        /**
         * Checks one candidate against the other entities of the transaction and against the database.
         *
         * Both are necessary: new entities are written at the end of the transaction, and queries do not find them
         * until then.
         *
         * @param entity The entity that is going to have the slug. It never competes with itself.
         * @param slug   The candidate.
         * @param groups The unique constraints to satisfy, see [SlugMappings.groupsOf].
         * @return True if no other entity has the slug within any of the constraints.
         */
        private fun isFree(entity: ISluggable, slug: String, groups: List<ConstraintGroup>): Boolean {
            if (SlugTransaction.current()?.isReserved(entity, slug, groups, mappings) == true) return false
            val mapping = mappings.of(entity.javaClass)
            val id = mappings.idOf(entity)
            return groups.map { it.values }.none { group ->
                mappings.typesWith(mapping, group.keys).any { isStored(it, slug, id, group, it.hasSubclassTables) }
            }
        }

        /**
         * Checks one candidate among the rows with certain values, like the default provider of version 0.1.8.
         *
         * @param entity     The entity that is going to have the slug. It never competes with itself.
         * @param slug       The candidate.
         * @param conditions The values by column name.
         * @return True if no other entity with these values has the slug.
         */
        private fun isFreeWithin(entity: ISluggable, slug: String, conditions: Map<String, Any?>): Boolean =
            SlugTransaction.current()?.isReservedWithin(entity, slug, conditions, mappings) != true &&
                !isStoredAnywhere(mappings.of(entity.javaClass), slug, mappings.idOf(entity), conditions)
    }

    /**
     * Checks whether a given slug already exists in the database for the specified entity type. Entity types that
     * share the column of the slug, such as the subclasses in a single-table hierarchy, share their slugs as well.
     *
     * @param entityClass The entity class to check.
     * @param slug The slug to check for existence.
     * @param entityId The ID of the entity to exclude from the check (useful for updates).
     * @param compositeConstraintFields A map of additional column or property names and values to apply as constraints
     * when checking for slug existence (e.g., for composite uniqueness). All of them have to match; a null value
     * matches entities without a value. Names that are not mapped are ignored.
     * @return True if the slug exists for another entity, false otherwise.
     * @throws RuntimeException if the query fails. The error is never reported as "does not exist", because that
     * would let a duplicate slug through.
     */
    fun slugExists(
        entityClass: KClass<*>,
        slug: String?,
        entityId: Any?,
        compositeConstraintFields: Map<String, Any?> = emptyMap()
    ): Boolean {
        if (slug.isNullOrBlank()) return false

        val mapping = mappings.of(entityClass.java)
        return isStoredAnywhere(mapping, slug, entityId, conditionsOf(mapping, compositeConstraintFields))
    }

    /**
     * Finds the columns for some names.
     *
     * @param mapping The mapping of the entity type.
     * @param fields  Values by the name of a column or property.
     * @return The values by column name, without the ones whose name is not mapped.
     */
    private fun conditionsOf(mapping: SlugMapping, fields: Map<String, Any?>): Map<String, Any?> =
        fields.entries.mapNotNull { (name, value) -> mapping.columnOf(name)?.let { it to value } }.toMap()

    /**
     * Queries for another entity with a slug, in the table of an entity type as well as in those of its subclasses.
     *
     * @param mapping    The slug mapping of the entity type.
     * @param slug       The slug to look for.
     * @param entityId   The identifier of the entity to leave out, or null if it does not have one yet.
     * @param conditions The values that have to match, by column name.
     * @return True if there is such an entity.
     */
    private fun isStoredAnywhere(
        mapping: SlugMapping,
        slug: String,
        entityId: Any?,
        conditions: Map<String, Any?>
    ): Boolean = mappings.typesWith(mapping, conditions.keys)
        .any { isStored(it, slug, entityId, conditions, isExactType = false) }

    /**
     * Queries for another entity of one type that has a given slug. The case of letters makes no difference.
     *
     * The query does not flush: it runs while Hibernate prepares an entity for its insert or update, and a flush at
     * that point would try to write the incomplete entity.
     *
     * @param mapping     The slug mapping of the type to query.
     * @param slug        The slug to look for.
     * @param entityId    The identifier of the entity to leave out, or null if it does not have one yet.
     * @param conditions  The values that have to match, by column name. A null value matches rows without a value.
     * @param isExactType Whether to leave out subclasses.
     * @return True if there is such an entity.
     */
    private fun isStored(
        mapping: SlugMapping,
        slug: String,
        entityId: Any?,
        conditions: Map<String, Any?>,
        isExactType: Boolean
    ): Boolean {
        val cb: CriteriaBuilder = entityManager.criteriaBuilder
        val query: CriteriaQuery<Long> = cb.createQuery(Long::class.java)
        val root: Root<*> = query.from(mapping.type)

        // Build predicates list
        val predicates = mutableListOf<Predicate>()

        // Add slug equality predicate
        predicates.add(cb.equal(cb.lower(root.get(mapping.property)), slug.lowercase()))

        // Add entity ID exclusion predicate (for updates)
        if (entityId != null) {
            predicates.add(cb.notEqual(root.get<Any>(mapping.idProperty), entityId))
        }

        // Add entity type predicate
        if (isExactType) {
            predicates.add(cb.equal(root.type(), cb.literal(mapping.type)))
        }

        // Add composite constraint field predicates
        for ((column, value) in conditions) {
            val path = root.get<Any>(mapping.propertyOf(column))
            predicates.add(if (value == null) cb.isNull(path) else cb.equal(path, value))
        }

        query.select(cb.count(root)).where(*predicates.toTypedArray())

        // Disable an auto-flush to prevent "detached entity passed to persist" errors
        // This happens when the entity has ID but is not yet managed
        return entityManager.createQuery(query)
            .setFlushMode(FlushModeType.COMMIT)
            .singleResult > 0
    }

    /**
     * Scans the JPA metamodel for entities with a slug that have class-level `@SlugSource`
     * with dot-notation paths and builds a reverse cascade dependency map in [SlugRegistry].
     *
     * Example: `@SlugSource("category.title", "title")` on `Article` registers:
     * `Category → CascadeDependency("category", "Article")`, with `title` as the property that matters.
     */
    private fun buildCascadeMap() {
        SlugRegistry.clearCascadeDependents()
        for (entityType in entityManagerFactory.metamodel.entities) {
            val entityClass = entityType.javaType ?: continue
            if (mappings.find(entityClass) == null) continue

            for (fieldPath in SlugSources.of(entityClass).paths) {
                if (!fieldPath.contains(".")) continue

                val firstSegment = fieldPath.substringBefore(".")
                val attribute = entityType.attributes.firstOrNull { it.name == firstSegment }
                // Only register cascade for actual JPA entities, not embedded objects
                val intermediateType = (attribute as? SingularAttribute<*, *>)?.type as? EntityType<*> ?: continue

                val dep = SlugRegistry.CascadeDependency(
                    fieldName = firstSegment,
                    // Not the name of the class: they differ for nested classes and for @Entity(name = "...")
                    entityName = entityType.name
                )
                SlugRegistry.registerCascadeSource(
                    intermediateType.javaType,
                    SlugRegistry.CascadeSource(dep, sourceProperty = fieldPath.split(".")[1])
                )
            }
        }
    }

    /**
     * Registers the listeners with Hibernate's [EventListenerRegistry], so that they see every entity without requiring
     * `@EntityListeners` on each entity class.
     *
     * They are appended: the cascade has to run after Hibernate's own flush listener has written the changes.
     *
     * @param cascade Whether [EnableSlug.cascade] is set.
     * @throws RuntimeException if Hibernate is not the JPA provider. The library cannot work without it, and that must
     * not go unnoticed.
     */
    private fun registerListeners(cascade: Boolean) {
        val registry = entityManagerFactory.unwrap(SessionFactoryImplementor::class.java)
            .serviceRegistry
            .requireService(EventListenerRegistry::class.java)
        if (cascade) {
            val listener = SlugCascadeListener(entityManager)
            registry.appendListeners(EventType.POST_INSERT, listener)
            registry.appendListeners(EventType.POST_UPDATE, listener)
            registry.appendListeners(EventType.FLUSH, listener)
            registry.appendListeners(EventType.AUTO_FLUSH, listener)
        }
        registry.appendListeners(EventType.PERSIST, SlugSessionListener)
        registry.appendListeners(EventType.MERGE, SlugSessionListener)
        registry.appendListeners(EventType.AUTO_FLUSH, SlugSessionListener)
        // After the cascade listener, which still needs the reservation to tell where a slug comes from
        val writeListener = SlugWriteListener(mappings)
        registry.appendListeners(EventType.POST_INSERT, writeListener)
        registry.appendListeners(EventType.POST_UPDATE, writeListener)
    }

    /**
     * Finds the [EnableSlug] annotation on any bean in the context.
     *
     * @return The annotation, or null if slug support is not enabled.
     */
    private fun findEnableSlug(): EnableSlug? =
        // Looked up through the context: the bean's own class can be a CGLIB subclass without the annotation.
        context.getBeanNamesForAnnotation<EnableSlug>()
            .firstNotNullOfOrNull { context.findAnnotationOnBean<EnableSlug>(it) }
}
