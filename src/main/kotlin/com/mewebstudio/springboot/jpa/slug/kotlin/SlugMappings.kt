/*
 * How Hibernate maps the slugs: the mapping of one entity type, the mappings of one session factory, and the integrator
 * that collects them at start-up. Everything that queries or changes slugs takes names, columns and constraints from
 * here.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.EntityManagerFactory
import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.hibernate.boot.Metadata
import org.hibernate.boot.spi.BootstrapContext
import org.hibernate.engine.spi.SelfDirtinessTracker
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.integrator.spi.Integrator
import org.hibernate.mapping.BasicValue
import org.hibernate.mapping.PersistentClass
import org.hibernate.mapping.Property
import org.hibernate.mapping.Table
import org.hibernate.mapping.UnionSubclass
import org.hibernate.metamodel.mapping.EntityIdentifierMapping
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.service.spi.SessionFactoryServiceRegistry
import org.hibernate.type.Type
import java.util.Collections
import java.util.WeakHashMap

/**
 * The column that holds slugs. Entity types that are mapped to the same column share their slugs.
 *
 * @property table The qualified name of the table.
 * @property name  The name of the column in it.
 */
internal data class SlugColumn(val table: String, val name: String)

/**
 * What an entity has in the other columns of one unique constraint of its slug. Two entities compete for a slug if they
 * match. Without other columns, the slug has to be unique on its own, and all entities match.
 *
 * @property values The values by column name.
 * @property types  Hibernate's types of these values by column name.
 */
internal class ConstraintGroup(val values: Map<String, Any?>, private val types: Map<String, Type>) {
    /**
     * Compares the values with those of another entity.
     *
     * @param other What the other entity has.
     * @return True if it is about the same columns, and has equal values in all of them.
     */
    fun matches(other: ConstraintGroup): Boolean = values.keys == other.values.keys && contains(other.values)

    /**
     * Compares some values.
     *
     * @param others Values by column name.
     * @return True if the entity has equal values in all of these columns. Hibernate decides what is equal: for the
     * database, 1.0 and 1.00 are the same number, although they are different objects.
     */
    fun contains(others: Map<String, Any?>): Boolean = others.all { (column, other) ->
        val type = types[column] ?: return false
        val value = values[column]
        value == other || value != null && type.returnedClass.isInstance(other) && type.isEqual(value, other)
    }
}

/**
 * How the slug of one entity type is mapped, taken from Hibernate's own mapping model. That model has the access
 * strategy, the naming strategy and the inheritance strategy already applied, which annotations alone do not tell.
 *
 * @param entity       The mapping model of the entity type.
 * @param slugProperty Its property for the slug, see [findSlugProperty].
 * @property hasListener Whether anything can generate slugs when an entity of this type is saved.
 */
internal class SlugMapping private constructor(
    entity: PersistentClass,
    slugProperty: Property,
    val hasListener: Boolean
) {
    /** The entity class. */
    val type: Class<*> = entity.mappedClass

    /** Whether the library manages the slug. Otherwise, the mapping only serves [SlugAutoConfiguration.slugExists]. */
    val isManaged: Boolean = ISluggable::class.java.isAssignableFrom(type)

    /** The name of the property that holds the slug. Queries take it from here. */
    val property: String = slugProperty.name

    /**
     * What queries call the identifier. If it consists of several properties, that is the name that Hibernate reserves
     * for it. Hibernate also accepts "id", but one of the properties can have that name.
     */
    val idProperty: String = entity.identifierProperty?.name ?: EntityIdentifierMapping.ID_ROLE_NAME

    /**
     * Whether subclasses have a table of their own that contains everything, and thereby other slugs. Queries find them
     * all the same unless they ask for the exact type.
     */
    val hasSubclassTables: Boolean = entity.directSubclasses.any { it is UnionSubclass }

    /** The column of the slug. */
    val column: SlugColumn

    /** The other columns of each unique constraint. An empty set means that the slug is unique on its own. */
    val constraints: List<Set<String>>

    /** The names of the plain properties in the table of the slug, by column name. */
    private val properties: Map<String, String>

    init {
        val slugColumn = checkNotNull(slugProperty.singleColumn)
        val table = entity.tableOf(slugProperty)
        column = SlugColumn(table.qualifiedTableName.toString(), slugColumn.name)
        properties = entity.propertyClosure
            .filter { it.value is BasicValue && entity.tableOf(it) == table }
            .mapNotNull { property -> property.singleColumn?.let { it.name to property.name } }
            .toMap()

        val others = entity.tablesWithConstraintsOf(table)
            .flatMap { it.uniqueKeys.values }
            .map { key -> key.columns.map { it.name }.toSet() }
            .filter { slugColumn.name in it }
            .map { it - slugColumn.name }
        val columns = if (slugColumn.isUnique || others.isEmpty() || others.any { it.isEmpty() }) {
            listOf(emptySet())
        } else {
            others.distinct()
        }
        constraints = columns.map { it intersect properties.keys }

        val unmapped = columns.flatten().toSet() - properties.keys
        if (isManaged && unmapped.isNotEmpty()) {
            logger.warn(
                "The slug of ${type.name} is checked without the columns $unmapped of its unique constraints: " +
                    "no plain property is mapped to them. Slugs can get a suffix that they do not need."
            )
        }
    }

    /**
     * Finds the property for a column.
     *
     * @param column The name of a column in the table of the slug.
     * @return The name of the plain property that is mapped to it, or null if there is none.
     */
    fun propertyOf(column: String): String? = properties[column]

    /**
     * Finds a column by its own name or by the one of its property.
     *
     * @param name The name of a column, in any case of letters, or of a property.
     * @return The name of the column, or null if there is none.
     */
    fun columnOf(name: String): String? =
        properties.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            ?: properties.entries.firstOrNull { it.value == name }?.key

    /**
     * Reads the slug from the values that Hibernate has written or loaded, instead of from the entity, which can have
     * others.
     *
     * @param persister The persister of the entity type.
     * @param state     The property values in the order of the persister.
     * @return The slug.
     */
    fun slugIn(persister: EntityPersister, state: Array<out Any?>): String? =
        state[persister.propertyNames.indexOf(property)] as String?

    /** Creates the mappings, and finds the tables that matter for them. */
    companion object {
        /** Reports constraints that the library cannot take into account. */
        private val logger: Log = LogFactory.getLog(SlugMapping::class.java)

        /**
         * Reads the mapping of an entity type, and checks its setup: mistakes show when the application starts, not
         * when the first entity is saved.
         *
         * @param entity           The mapping model of the entity type.
         * @param callbacksEnabled Whether Hibernate calls entity listeners at all.
         * @return The mapping, or null if the entity has no slug that is mapped to a column.
         * @throws SlugOperationException if the entity marks something that cannot hold the slug, or if a piece of the
         * setup is missing, see [SlugRequirements.check].
         */
        fun of(entity: PersistentClass, callbacksEnabled: Boolean): SlugMapping? {
            val slugProperty = entity.findSlugProperty()
            val hasListener = SlugRequirements.check(entity, slugProperty, callbacksEnabled)
            val property = slugProperty ?: entity.findUnmanagedSlugProperty() ?: return null
            return SlugMapping(entity, property, hasListener)
        }

        /**
         * Finds the table that a property is stored in.
         *
         * @param property A property of the entity.
         * @return The table. With a table per class, inherited properties still refer to the table of the superclass,
         * although the entity has its own.
         */
        private fun PersistentClass.tableOf(property: Property): Table =
            if (this is UnionSubclass) table else property.value.table

        /**
         * Finds the tables whose unique constraints apply to the slug.
         *
         * @param slugTable The table of the slug.
         * @return Usually that table alone. With a table per class, the constraints of the superclasses are repeated
         * for the entity's own table, but the model has them only once.
         */
        private fun PersistentClass.tablesWithConstraintsOf(slugTable: Table): List<Table> =
            if (this is UnionSubclass) {
                generateSequence<PersistentClass>(this) { it.superclass }.map { it.table }.toList()
            } else {
                listOf(slugTable)
            }
    }
}

/**
 * The slug mappings of one [EntityManagerFactory], and access to the slugs and identifiers of its entities.
 *
 * @property factory Hibernate's side of that factory.
 * @property byType  The mappings of all entities with a slug, including those that the library does not manage.
 */
internal class SlugMappings private constructor(
    private val factory: SessionFactoryImplementor,
    private val byType: Map<Class<*>, SlugMapping>
) {
    /**
     * Finds the mapping of an entity type.
     *
     * @param type The entity class.
     * @return The mapping, or null if the type is not an [ISluggable] entity with a slug that is mapped to a column.
     */
    fun find(type: Class<*>): SlugMapping? = byType[type]?.takeIf { it.isManaged }

    /**
     * Returns the mapping of an entity type that has to have one. The library does not need to manage its slug.
     *
     * @param type The entity class.
     * @return The mapping.
     * @throws SlugOperationException if the type is not an entity with a mapped slug.
     */
    fun of(type: Class<*>): SlugMapping =
        byType[type] ?: throw SlugOperationException("${type.name} is not an entity with a mapped slug")

    /**
     * Reads the current slug of an entity.
     *
     * @param entity An entity with a slug, not a proxy.
     * @return The slug, or null if it has none yet.
     */
    fun slugOf(entity: ISluggable): String? {
        val legacySlug = legacySlugOf(entity, find(entity.javaClass)?.property)
        if (legacySlug != null) return legacySlug.get()
        return persisterOf(entity).getPropertyValue(entity, of(entity.javaClass).property) as String?
    }

    /**
     * Gives an entity another slug.
     *
     * @param entity An entity with a slug, not a proxy.
     * @param slug   The new slug.
     */
    fun setSlug(entity: ISluggable, slug: String?) {
        val legacySlug = legacySlugOf(entity, find(entity.javaClass)?.property)
        if (legacySlug != null) {
            legacySlug.set(slug)
            return
        }
        val property = of(entity.javaClass).property
        persisterOf(entity).findAttributeMapping(property).setValue(entity, slug)
        // An entity with enhanced bytecode reports its changes itself, but only those made through its own code
        (entity as? SelfDirtinessTracker)?.`$$_hibernate_trackChange`(property)
    }

    /**
     * Reads the identifier of an entity.
     *
     * @param entity An entity, not a proxy.
     * @return The identifier, or null if the entity does not have one yet. Primitive identifiers have a value even
     * then, usually 0; Hibernate knows which one stands for "none".
     */
    fun idOf(entity: ISluggable): Any? {
        val mapping = persisterOf(entity).identifierMapping
        val id: Any? = mapping.getIdentifier(entity)
        return id.takeUnless { mapping.unsavedStrategy.isUnsaved(it) == true }
    }

    /**
     * Returns Hibernate's runtime model of an entity.
     *
     * @param entity An entity, not a proxy.
     * @return The persister of its class.
     */
    private fun persisterOf(entity: ISluggable): EntityPersister =
        factory.mappingMetamodel.getEntityDescriptor(entity.javaClass)

    /**
     * Returns the unique constraints that the slug of an entity has to satisfy. A slug is taken if it is taken within
     * any of them. Without a composite constraint the slug has to be unique in its column.
     *
     * @param entity An entity with a slug, not a proxy.
     * @return One group per constraint. No group at all means that the slug is not mapped to a column, so there is
     * nothing to compare it with.
     */
    fun groupsOf(entity: ISluggable): List<ConstraintGroup> =
        find(entity.javaClass)?.constraints.orEmpty().map { groupOf(entity, it) }

    /**
     * Reads some columns of an entity.
     *
     * @param entity  An entity with a slug, not a proxy.
     * @param columns The names of columns in the table of the slug.
     * @return The current values. Columns that no plain property of the entity is mapped to are missing.
     */
    fun groupOf(entity: ISluggable, columns: Set<String>): ConstraintGroup {
        val mapping = of(entity.javaClass)
        val persister = persisterOf(entity)
        val properties = columns.mapNotNull { column -> mapping.propertyOf(column)?.let { column to it } }.toMap()
        return ConstraintGroup(
            properties.mapValues { (_, property) -> persister.getPropertyValue(entity, property) },
            properties.mapValues { (_, property) -> persister.propertyTypes[persister.propertyNames.indexOf(property)] }
        )
    }

    /**
     * Returns the values of all columns that share a unique constraint with the slug, for providers that take them from
     * [ISluggableProvider.generateSlug]. [groupsOf] keeps separate constraints apart.
     *
     * @param entity An entity with a slug, not a proxy.
     * @return The values by column name, without the ones that are null.
     */
    fun constraintFieldsOf(entity: ISluggable): Map<String, Any?> =
        groupsOf(entity).flatMap { it.values.entries }.filter { it.value != null }.associate { it.key to it.value }

    /**
     * Returns the entity types to query for slugs, so that a condition on other columns can be applied. These are the
     * topmost types that have all of these columns: the root of an inheritance hierarchy if the root has them,
     * otherwise the subclasses that do.
     *
     * @param mapping The mapping whose slug column is to be searched.
     * @param columns The columns of the condition.
     * @return The mappings of the types to query.
     */
    fun typesWith(mapping: SlugMapping, columns: Set<String>): List<SlugMapping> {
        val candidates = byType.values.filter { type ->
            type.isManaged == mapping.isManaged && type.column == mapping.column &&
                columns.all { type.propertyOf(it) != null }
        }
        return candidates.filter { type ->
            candidates.none { it !== type && it.type.isAssignableFrom(type.type) }
        }
    }

    /** Keeps the mappings from the start of a factory until it is closed. */
    companion object {
        /**
         * The mappings of all running factories. They have to outlive the start of Hibernate, and there is no place in
         * the factory for them. [SlugMappingIntegrator] removes them when a factory is closed. The keys are weak: a
         * factory that is never closed can still be garbage collected.
         */
        private val byFactory: MutableMap<SessionFactoryImplementor, Map<Class<*>, SlugMapping>> =
            Collections.synchronizedMap(WeakHashMap())

        /**
         * Returns the mappings that [SlugMappingIntegrator] collected while a factory was built.
         *
         * @param entityManagerFactory The factory, or Spring's proxy for it.
         * @return Its slug mappings.
         * @throws SlugOperationException if there are none, because Hibernate did not find the integrator.
         */
        fun of(entityManagerFactory: EntityManagerFactory): SlugMappings {
            val factory = entityManagerFactory.unwrap(SessionFactoryImplementor::class.java)
            val byType = byFactory[factory] ?: throw SlugOperationException(
                "Hibernate did not run ${SlugMappingIntegrator::class.java.name}: " +
                    "the library's META-INF/services entry is missing from the classpath"
            )
            return SlugMappings(factory, byType)
        }

        /**
         * Returns the mappings of any running factory with an entity class, for code that does not know the factory of
         * an entity. That is enough to read and set its slug: every factory finds the same property in the same class.
         *
         * @param type The entity class.
         * @return The slug mappings of the factory.
         * @throws SlugOperationException if no factory has the class as an entity with a slug.
         */
        fun anyWith(type: Class<*>): SlugMappings = synchronized(byFactory) {
            byFactory.entries.firstOrNull { type in it.value }
                ?.let { (factory, byType) -> SlugMappings(factory, byType) }
        } ?: throw SlugOperationException("${type.name} is not an entity with a mapped slug")

        /**
         * Collects the mappings of a new factory.
         *
         * @param factory  The factory that is being built.
         * @param metadata The mapping model of its entities.
         * @throws SlugOperationException if an entity is not set up correctly. The application does not start then.
         */
        fun add(factory: SessionFactoryImplementor, metadata: Metadata) {
            val callbacksEnabled = factory.sessionFactoryOptions.areJPACallbacksEnabled()
            byFactory[factory] = metadata.entityBindings
                .mapNotNull { SlugMapping.of(it, callbacksEnabled) }
                .associateBy { it.type }
        }

        /**
         * Forgets the mappings of a factory that is being closed.
         *
         * @param factory The factory.
         */
        fun remove(factory: SessionFactoryImplementor) {
            byFactory.remove(factory)
        }
    }
}

/**
 * Collects the slug mappings while Hibernate builds its session factory; the mapping model is not available later.
 *
 * Hibernate finds this class through `META-INF/services` and creates it itself. Applications do not use it.
 *
 * @since 0.1.9
 */
class SlugMappingIntegrator : Integrator {
    /**
     * Collects the slug mappings of a factory that is being built.
     *
     * @param metadata         The mapping model of its entities.
     * @param bootstrapContext Not used.
     * @param sessionFactory   The factory.
     * @throws SlugOperationException if an entity is not set up correctly. The application does not start then.
     */
    override fun integrate(
        metadata: Metadata,
        bootstrapContext: BootstrapContext,
        sessionFactory: SessionFactoryImplementor
    ) = SlugMappings.add(sessionFactory, metadata)

    /**
     * Forgets the slug mappings of a factory that is being closed.
     *
     * @param sessionFactory  The factory.
     * @param serviceRegistry Not used.
     */
    override fun disintegrate(
        sessionFactory: SessionFactoryImplementor,
        serviceRegistry: SessionFactoryServiceRegistry
    ) = SlugMappings.remove(sessionFactory)
}
