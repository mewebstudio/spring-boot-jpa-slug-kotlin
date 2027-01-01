package com.mewebstudio.springboot.jpa.slug.kotlin

import com.mewebstudio.springboot.jpa.slug.kotlin.SlugTransaction.SlugOrigin
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityNotFoundException
import jakarta.persistence.FlushModeType
import jakarta.persistence.LockModeType
import jakarta.persistence.OptimisticLockException
import jakarta.persistence.Query
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Path
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import jakarta.persistence.metamodel.EntityType
import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.hibernate.Hibernate
import org.hibernate.UnresolvableObjectException
import org.hibernate.engine.spi.EntityEntry
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.event.spi.AutoFlushEvent
import org.hibernate.event.spi.AutoFlushEventListener
import org.hibernate.event.spi.FlushEvent
import org.hibernate.event.spi.FlushEventListener
import org.hibernate.event.spi.PostInsertEvent
import org.hibernate.event.spi.PostInsertEventListener
import org.hibernate.event.spi.PostUpdateEvent
import org.hibernate.event.spi.PostUpdateEventListener
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.query.criteria.HibernateCriteriaBuilder
import org.hibernate.query.criteria.JpaCriteriaUpdate
import org.hibernate.type.descriptor.java.JavaType
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Hibernate listener that cascades slug regeneration to dependent entities. Enabled by [EnableSlug.cascade].
 *
 * When a property that slugs are built from is updated (e.g. the `title` of a `Category`), this listener finds all
 * entities with a slug that reference it via a dot-notation `@SlugSource` path (e.g. `@SlugSource("category.title",
 * "title")`) and refreshes their slugs with one update each. A slug is refreshed only if it is the one generated
 * from the previous value. The row is locked and read again before that is decided, so a slug that another transaction
 * has changed is kept.
 *
 * `onPostUpdate` fires while Hibernate is executing the flush action queue; issuing DML there would mutate that queue
 * mid-iteration and throw [java.util.ConcurrentModificationException]. It therefore only records the update. The
 * refresh runs as soon as that flush has finished: this listener is appended to the flush listeners, so Hibernate calls
 * it after its own. That is still inside the transaction of the update, on the same connection. Both commit together,
 * or neither does.
 *
 * The listener avoids `PostUpdateEvent.getSession()`, whose return type differs between Hibernate 6 and 7.
 *
 * Registered programmatically by [SlugAutoConfiguration] — no `@EntityListeners` needed on the entity.
 *
 * @property entityManager Takes part in the current transaction, so that the refresh uses its session and connection.
 */
class SlugCascadeListener(
    private val entityManager: EntityManager
) : PostInsertEventListener, PostUpdateEventListener, FlushEventListener, AutoFlushEventListener {
    /** How the entities map their slugs. Read on first use, when the factory is complete. */
    private val mappings: SlugMappings by lazy { SlugMappings.of(entityManager.entityManagerFactory) }

    /**
     * Records a written update if slugs depend on it, or if the entity has a slug itself.
     *
     * An update outside a Spring-managed transaction is not recorded, because nothing would tell when to forget it.
     * It is logged if slugs depend on it.
     *
     * @param event The update that Hibernate has just executed.
     */
    override fun onPostUpdate(event: PostUpdateEvent) {
        val updatedEntity = event.entity
        val slugMapping = mappings.find(updatedEntity.javaClass)
        val dependents = SlugRegistry.getCascadeSources(updatedEntity::class.java)
            .filter { isSourceUpdated(event, it) }
            .map { it.dependency }
            .distinct()
        if (dependents.isEmpty() && slugMapping == null) return

        val transaction = SlugTransaction.current()
        if (transaction == null || !entityManager.contains(updatedEntity)) {
            if (dependents.isNotEmpty()) {
                logger.warn(
                    "Slugs that depend on ${updatedEntity::class.java.name} with id ${event.id} are not refreshed: " +
                        "it was updated outside of a Spring-managed transaction"
                )
            }
            return
        }
        val slugOrigin = when {
            updatedEntity !is ISluggable || slugMapping == null -> SlugOrigin.UNCHANGED
            transaction.isGenerated(updatedEntity, slugMapping, event.persister, event.state) -> SlugOrigin.GENERATED
            event.oldState?.let { slugMapping.slugIn(event.persister, it) } ==
                slugMapping.slugIn(event.persister, event.state) -> SlugOrigin.UNCHANGED

            else -> SlugOrigin.ASSIGNED
        }
        transaction.add(
            SlugTransaction.PendingUpdate(
                updatedEntity, event.persister, event.id, event.oldState, slugOrigin, dependents
            )
        )
    }

    /**
     * Records who chose the slug of a new entity. It can refer to an entity that is updated in the same flush, and is
     * then found as a dependent. Only the reservation tells an assigned slug from a generated one, and it ends
     * here.
     *
     * @param event The insert that Hibernate has just executed.
     */
    override fun onPostInsert(event: PostInsertEvent) {
        val entity = event.entity as? ISluggable ?: return
        val slugMapping = mappings.find(entity.javaClass) ?: return
        val transaction = SlugTransaction.current() ?: return
        val isGenerated = transaction.isGenerated(entity, slugMapping, event.persister, event.state)
        val slugOrigin = if (isGenerated) SlugOrigin.GENERATED else SlugOrigin.ASSIGNED
        transaction.add(
            SlugTransaction.PendingUpdate(entity, event.persister, event.id, null, slugOrigin, emptyList())
        )
    }

    /**
     * Tells whether the library generated the slug that has just been written.
     *
     * @param entity       The entity that was written.
     * @param mapping      The slug mapping of its type.
     * @param persister    The persister of its type.
     * @param writtenState The written values. The entity itself can have others by now.
     * @return False if the application chose the slug, or if there is none.
     */
    private fun SlugTransaction.isGenerated(
        entity: ISluggable,
        mapping: SlugMapping,
        persister: EntityPersister,
        writtenState: Array<out Any?>
    ): Boolean = isGenerated(entity, mapping.column, mapping.slugIn(persister, writtenState))

    /**
     * Refreshes the dependents once Hibernate has written everything of an explicit flush or a commit.
     *
     * @param event The flush that has finished.
     */
    override fun onFlush(event: FlushEvent) = refreshDependents(event)

    /**
     * Refreshes the dependents after a flush that a query has caused, so that the query finds the new slugs.
     *
     * Hibernate raises this event before every query, whether it has flushed for it or not. Without a flush nothing has
     * been written, and the recorded updates have to wait for the one that comes.
     *
     * @param event The flush, or the decision against it.
     */
    override fun onAutoFlush(event: AutoFlushEvent) {
        if (event.isFlushRequired) refreshDependents(event)
    }

    /**
     * Declines calls after the commit: the refresh belongs to the transaction of the update.
     *
     * Hibernate 6 declares this method abstract, Hibernate 7 has a default implementation.
     *
     * @param persister The persister of the written entity type.
     * @return Always false.
     */
    override fun requiresPostCommitHandling(persister: EntityPersister): Boolean = false

    /**
     * Tells whether an update touched the property that the dependent slugs are built from. This saves the queries for
     * updates that cannot matter.
     *
     * @param event  The update.
     * @param source The dependency on the updated entity.
     * @return True if the property has changed, or if that is unknown: it is a computed property, or Hibernate did not
     * record the changes.
     */
    private fun isSourceUpdated(event: PostUpdateEvent, source: SlugRegistry.CascadeSource): Boolean {
        val dirtyProperties = event.dirtyProperties ?: return true
        val index = event.persister.propertyNames.indexOf(source.sourceProperty)
        return index < 0 || index in dirtyProperties
    }

    /**
     * Refreshes the slugs that depend on the updates recorded so far, and forgets these.
     *
     * @param event The flush that has written the updates. Flushes of other sessions are ignored: the dependents have
     * to be loaded into the session that the transaction commits.
     */
    private fun refreshDependents(event: FlushEvent) {
        val transaction = SlugTransaction.current() ?: return
        val session = entityManager.unwrap(SessionImplementor::class.java)
        if (event.session !== session) return

        val updates = transaction.takePendingUpdates()
        if (updates.any { it.dependents.isNotEmpty() }) SlugRefresh(updates, session).run()
    }

    /**
     * Refreshes the slugs that depend on the updates of one flush.
     *
     * @property updates All recorded updates and inserts of the flush.
     * @property session The session that has flushed.
     */
    private inner class SlugRefresh(
        private val updates: List<SlugTransaction.PendingUpdate>,
        private val session: SessionImplementor
    ) {
        /**
         * What was known about a dependent before its row was locked. Another transaction can have changed the row in
         * the meantime.
         *
         * @property dependent The managed entity. It is read again under the lock.
         */
        private inner class Observation(val dependent: ISluggable) {
            /** Its slug at that time. */
            val slug: String? = mappings.slugOf(dependent)

            /** What the slug was built from, or null if that is unknown. */
            val source: String? = previousSourceOf(dependent)
        }

        /** Who chose the slugs that this flush has written, by entity instance. */
        private val slugOrigins = IdentityHashMap<Any, SlugOrigin>()

        /**
         * The state before the update, by entity instance. It covers the whole flush: a slug can depend on several of
         * its updates.
         */
        private val previousStates = IdentityHashMap<Any, Any>()

        /** The other entities that slugs are built from, as far as they have been read again. */
        private val reloaded = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

        init {
            for (update in updates) {
                slugOrigins[update.entity] = update.slugOrigin
                val previous = session.instanceOf(update.persister, update.id, update.previousState) ?: continue
                previousStates[update.entity] = previous
            }
        }

        /**
         * Refreshes all dependents and logs the ones whose slug is kept.
         *
         * It locks all rows before it decides about any of them, and in an order that is the same in every transaction.
         * Transactions that need the same rows wait for each other instead of running into a deadlock.
         *
         * @throws OptimisticLockException if another transaction deleted a dependent. The transaction can be repeated.
         */
        fun run() {
            val (assigned, candidates) = findDependents().asSequence()
                .filterNot { isUpToDate(it) }
                .map(::RowKey).sorted().map { it.entity }
                .partition { slugOrigins[it] == SlugOrigin.ASSIGNED }
            val observations = candidates.map(::Observation)
            candidates.forEach(::lock)

            val (manual, changed) = observations.filterNot(::refreshSlug)
                .partition { mappings.slugOf(it.dependent) == it.slug }
                .let { (same, other) -> assigned + same.map { it.dependent } to other.map { it.dependent } }
            report(changed) { logger.warn("Kept slugs that another transaction has changed: $it") }
            report(manual) { logger.info("Kept slugs that were not generated from the previous values: $it") }
        }

        /**
         * Finds the entities that refer to an updated one. Several associations can lead to the same entity; it is
         * returned once.
         *
         * @return The managed entities, without lazy proxies around them.
         */
        private fun findDependents(): Set<ISluggable> {
            val dependents = Collections.newSetFromMap(IdentityHashMap<ISluggable, Boolean>())
            for (update in updates) {
                for (dependency in update.dependents) {
                    findReferrers(dependency, update.entity)
                        // The persistence context can hold a lazy proxy for the entity
                        .mapNotNull { Hibernate.unproxy(it) as? ISluggable }
                        // An entity that gets no slug when it is saved must not get one here
                        .filterTo(dependents) { mappings.find(it.javaClass)?.hasListener == true }
                }
            }
            return dependents
        }

        /**
         * Queries for the entities of one dependency that refer to an updated entity.
         *
         * The query does not flush: the flush that has just finished has written everything, and another one would
         * start over.
         *
         * @param dependency The type of the entities and their association to the updated one.
         * @param updated    The updated entity.
         * @return The managed entities, possibly as lazy proxies.
         * @throws IllegalArgumentException if the dependency names no entity, or no property of it.
         */
        private fun findReferrers(dependency: SlugRegistry.CascadeDependency, updated: Any): List<Any> {
            val type: EntityType<*> = entityManager.metamodel.entities.firstOrNull { it.name == dependency.entityName }
                ?: throw IllegalArgumentException("No entity is named ${dependency.entityName}")
            val builder: CriteriaBuilder = entityManager.criteriaBuilder
            val query: CriteriaQuery<Any> = builder.createQuery()
            val root: Root<*> = query.from(type)
            query.select(root).where(
                builder.equal(root.get<Any>(dependency.fieldName), builder.parameter(updated.javaClass, "updated"))
            )
            return entityManager.createQuery(query)
                .setParameter("updated", updated)
                .setFlushMode(FlushModeType.COMMIT)
                .resultList
        }

        /**
         * Tells whether there is nothing to do for a dependent.
         *
         * @param dependent The entity to check.
         * @return True if the slug matches the current values, or if there are none to build it from.
         */
        private fun isUpToDate(dependent: ISluggable): Boolean {
            val sourceValue = SlugListener.findSlugFieldValue(dependent)
            if (sourceValue.isNullOrBlank()) return true
            val slug = mappings.slugOf(dependent)
            return !slug.isNullOrBlank() && SlugListener.isGeneratedFrom(slug, sourceValue)
        }

        /**
         * Tells whether the application chose the slug of a dependent, so that it has to be kept. That is not the case
         * if the library generated the slug in this flush, or from values that this flush has replaced.
         *
         * @param observation What was known about the entity before it was locked. It has been read again since then.
         * @return True if the application chose the slug, or if its origin is unknown. A missing slug counts as
         * generated.
         */
        private fun isAssigned(observation: Observation): Boolean {
            val dependent = observation.dependent
            val slug = mappings.slugOf(dependent)
            if (slug.isNullOrBlank() || slugOrigins[dependent] == SlugOrigin.GENERATED) return false
            val source = previousSourceOf(dependent)
            if (!SlugListener.isGeneratedFrom(slug, source)) return true
            // The library replaces a slug only if its source has changed. Otherwise, another transaction assigned it.
            return !observation.slug.isNullOrBlank() && slug != observation.slug &&
                SlugUtil.generate(source) == SlugUtil.generate(observation.source)
        }

        /**
         * Reads what the slug of a dependent was built from before this flush.
         *
         * @param dependent The entity.
         * @return The source, or null if it is empty or cannot be read.
         */
        private fun previousSourceOf(dependent: ISluggable): String? =
            SlugListener.findPreviousSource(previousStates[dependent] ?: dependent) {
                previousStates[Hibernate.unproxy(it)] ?: it
            }

        /**
         * Gives a locked dependent a new slug, unless its slug was chosen by the application.
         *
         * @param observation What was known about the entity before it was locked. It has been read again since then.
         * @return False if the slug was kept, although it does not match the current values.
         */
        private fun refreshSlug(observation: Observation): Boolean {
            val dependent = observation.dependent
            if (isUpToDate(dependent)) return true
            if (isAssigned(observation)) {
                // Another transaction can have refreshed the slug after a change that this session has not seen yet.
                reloadSources(dependent)
                if (isUpToDate(dependent)) return true
                if (isAssigned(observation)) return false
            }
            replaceSlug(dependent)
            return true
        }

        /**
         * Reads the entities again that a slug is built from, except for the ones that this flush has updated. Their
         * current values explain a slug that another transaction has generated in the meantime.
         *
         * @param dependent The entity with the slug.
         */
        private fun reloadSources(dependent: ISluggable) {
            val sources = mutableListOf<Any>()
            SlugListener.findSlugFieldValue(dependent) { value -> value.also { sources += Hibernate.unproxy(it) } }
            sources.filter { it !in slugOrigins && session.persistenceContext.isEntryFor(it) }
                .filter(reloaded::add)
                .forEach(::reload)
        }

        /**
         * Locks the row of a dependent until the end of the transaction, and reads the entity again.
         *
         * These are two queries, because a refresh with a lock mode is not always possible: Hibernate 7 cannot lock an
         * entity that has a composite identifier and an eager association.
         *
         * @param dependent The managed entity.
         * @throws OptimisticLockException if the row no longer exists.
         */
        private fun lock(dependent: ISluggable) {
            lockQuery(dependent.javaClass, session.persistenceContext.getEntry(dependent)).resultList
            reload(dependent)
        }

        /**
         * Builds the query that locks the row with the slug of one entity. It does not flush.
         *
         * @param type  The class of the entity.
         * @param entry How the entity was read.
         * @return The query, ready to be executed.
         */
        private fun lockQuery(type: Class<out ISluggable>, entry: EntityEntry): Query {
            val mapping = mappings.of(type)
            val builder: CriteriaBuilder = entityManager.criteriaBuilder
            val query: CriteriaQuery<String> = builder.createQuery(String::class.java)
            val root: Root<out ISluggable> = query.from(type)
            query.select(root.get(mapping.property)).where(
                builder.equal(
                    root.get<Any>(mapping.idProperty),
                    builder.parameter(entry.persister.identifierType.returnedClass, "id")
                )
            )
            return entityManager.createQuery(query)
                .setParameter("id", entry.id)
                .setFlushMode(FlushModeType.COMMIT)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
        }

        /**
         * Replaces the state of a managed entity by the stored one. Nothing is lost: the flush has written all changes.
         *
         * @param entity The entity to read again.
         * @throws OptimisticLockException if the row no longer exists. Spring turns it into an exception that
         * says "try again".
         */
        private fun reload(entity: Any) {
            try {
                entityManager.refresh(entity, LockModeType.NONE)
            } catch (e: RuntimeException) {
                // Hibernate 6 throws its own exception here, Hibernate 7 the one of JPA
                if (e !is UnresolvableObjectException && e !is EntityNotFoundException) throw e
                // Not as the cause: Spring would translate that one instead, and it does not say "try again".
                throw OptimisticLockException(
                    "${entity.javaClass.name} was deleted by another transaction", null, entity
                ).apply { addSuppressed(e) }
            }
        }

        /**
         * Generates a new slug and writes it with an update that applies only to the row as it was read. Versioned
         * entities get a new version.
         *
         * The query does not flush. The entity is then read again: it is managed, and otherwise a later update
         * of it would write the old slug back.
         *
         * @param dependent The locked entity.
         * @throws OptimisticLockException if the row has changed in spite of the lock, for example through SQL of the
         * same transaction.
         */
        private fun replaceSlug(dependent: ISluggable) {
            val sourceValue = SlugListener.findSlugFieldValue(dependent).orEmpty()
            val newSlug = SlugListener.generateSlug(dependent, sourceValue, mappings)

            val previousSlug = mappings.slugOf(dependent)
            val entry = session.persistenceContext.getEntry(dependent)
            if (slugUpdate(dependent.javaClass, entry, newSlug, previousSlug).executeUpdate() == 0) {
                throw OptimisticLockException(
                    "The slug '$previousSlug' was changed during its refresh", null, dependent
                )
            }

            // The dependent is managed. Without this, a later update of it would write the old slug back.
            reload(dependent)
        }

        /**
         * Builds the update that replaces the slug of one row, provided that the row still is as it was read. The
         * version of a versioned entity is a condition, too, and is incremented.
         *
         * @param T            The entity type.
         * @param type         The class of the entity.
         * @param entry        How the entity was read.
         * @param newSlug      The slug to write.
         * @param previousSlug The slug that was read, or null if there was none.
         * @return The update, ready to be executed. It does not flush.
         */
        private fun <T : Any> slugUpdate(
            type: Class<T>,
            entry: EntityEntry,
            newSlug: String,
            previousSlug: String?
        ): Query {
            val mapping = mappings.of(type)
            // Hibernate's form of the Criteria API: the one of JPA cannot increment the version
            val builder: HibernateCriteriaBuilder = session.criteriaBuilder
            val update: JpaCriteriaUpdate<T> = builder.createCriteriaUpdate(type)
            val root: Root<T> = update.from(type)
            val slug: Path<String> = root.get(mapping.property)
            update.set(slug, builder.parameter(String::class.java, "newSlug"))

            val conditions = mutableListOf<Predicate>(
                // The path does not know the type is a generic property: it says Object, which Hibernate 7 rejects
                builder.equal(
                    root.get<Any>(mapping.idProperty),
                    builder.parameter(entry.persister.identifierType.returnedClass, "id")
                ),
                if (previousSlug == null) {
                    builder.isNull(slug)
                } else {
                    builder.equal(slug, builder.parameter(String::class.java, "previousSlug"))
                }
            )
            val versionProperty = entry.persister.versionMapping?.versionAttribute?.attributeName
            if (versionProperty != null) {
                conditions += builder.equal(
                    root.get<Any>(versionProperty),
                    builder.parameter(entry.persister.versionType.returnedClass, "version")
                )
                update.versioned()
            }
            update.where(*conditions.toTypedArray())

            val query: Query = entityManager.createQuery(update)
                .setFlushMode(FlushModeType.COMMIT)
                .setParameter("newSlug", newSlug)
                .setParameter("id", entry.id)
            if (previousSlug != null) query.setParameter("previousSlug", previousSlug)
            if (versionProperty != null) query.setParameter("version", entry.version)
            return query
        }

        /**
         * Logs the entities whose slug was kept, if there are any.
         *
         * @param dependents The entities.
         * @param log        Receives their types and identifiers as text.
         */
        private fun report(dependents: List<ISluggable>, log: (String) -> Unit) {
            if (dependents.isEmpty()) return
            log(
                dependents.groupBy({ it.javaClass.name }, mappings::idOf)
                    .entries.joinToString { (type, ids) -> "$type with id $ids" }
            )
        }

        /**
         * Defines the order in which rows are locked: by type, then by the columns of the identifier. It is the same in
         * every transaction, and two rows are never equal.
         *
         * @property entity A managed entity.
         */
        private inner class RowKey(val entity: ISluggable) : Comparable<RowKey> {
            /** The name of the type at the root of the hierarchy, because all its subclasses share the identifiers. */
            private val type: String

            /** What the row has in the columns of its identifier. */
            private val columns: List<ColumnValue<*>>

            init {
                val entry = session.persistenceContext.getEntry(entity)
                type = entry.persister.rootEntityName
                columns = buildList {
                    entry.persister.identifierMapping.forEachJdbcValue(
                        entry.id, { _, value, mapping -> add(ColumnValue(mapping.jdbcJavaType, value)) }, session
                    )
                }
            }

            /**
             * Compares the types first, then column by column.
             *
             * @param other Another row.
             * @return A negative number, zero for the same row, or a positive number.
             */
            override fun compareTo(other: RowKey): Int = type.compareTo(other.type).takeIf { it != 0 }
                ?: columns.zip(other.columns).firstNotNullOfOrNull { (a, b) -> a.compareTo(b).takeIf { it != 0 } }
                ?: 0
        }
    }

    /**
     * The value of a column that belongs to an identifier.
     *
     * @param T     The class of the value.
     * @param value The value.
     * @property type Hibernate's description of the class.
     */
    private class ColumnValue<T>(private val type: JavaType<T>, value: Any?) {
        /** The value. */
        private val value: T = type.javaTypeClass.cast(value)

        /**
         * Compares the values.
         *
         * @param other The value of another row in the same column.
         * @return A negative number, zero for the same value, or a positive number. Values without an order, such as
         * bytes, are compared by the text that Hibernate has for them.
         */
        fun compareTo(other: ColumnValue<*>): Int {
            val otherValue = type.javaTypeClass.cast(other.value)
            val comparator = type.comparator ?: compareBy { type.toString(it) }
            return comparator.compare(value, otherValue)
        }
    }

    /** Holds the logger. */
    private companion object {
        /** Reports slugs that are kept, and updates that are not followed. */
        private val logger: Log = LogFactory.getLog(SlugCascadeListener::class.java)
    }
}
