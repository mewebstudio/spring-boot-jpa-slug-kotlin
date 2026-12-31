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
        val dependents = SlugRegistry.getCascadeDependents(updatedEntity::class.java)
            .filter { isSourceUpdated(event, it) }
            .distinctBy { it.entityName to it.fieldName }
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
     * @param event      The update.
     * @param dependency The dependency on the updated entity.
     * @return True if the property has changed, or if that is unknown: it is a computed property, or Hibernate did not
     * record the changes.
     */
    private fun isSourceUpdated(event: PostUpdateEvent, dependency: SlugRegistry.CascadeDependency): Boolean {
        val dirtyProperties = event.dirtyProperties ?: return true
        val index = event.persister.propertyNames.indexOf(dependency.sourceProperty)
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
            val (assigned, candidates) = findDependents()
                .filterNot { isUpToDate(it) }
                .sortedWith(lockOrder)
                .partition { slugOrigins[it] == SlugOrigin.ASSIGNED }
            val slugsRead = candidates.map(mappings::slugOf)
            candidates.forEach { reload(it, LockModeType.PESSIMISTIC_WRITE) }

            val changed = mutableListOf<ISluggable>()
            val manual = assigned.toMutableList()
            for ((dependent, slugRead) in candidates.zip(slugsRead)) {
                if (refreshSlug(dependent)) continue
                if (mappings.slugOf(dependent) == slugRead) manual += dependent else changed += dependent
            }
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
         * @param dependent The entity to check, in the state that is stored.
         * @return True if the application chose the slug, or if its origin is unknown. A missing slug counts as
         * generated.
         */
        private fun isAssigned(dependent: ISluggable): Boolean {
            val slug = mappings.slugOf(dependent)
            if (slug.isNullOrBlank() || slugOrigins[dependent] == SlugOrigin.GENERATED) return false
            return !SlugListener.isGeneratedFromPrevious(slug, previousStates[dependent] ?: dependent) {
                previousStates[Hibernate.unproxy(it)] ?: it
            }
        }

        /**
         * Gives a locked dependent a new slug, unless its slug was chosen by the application.
         *
         * @param dependent The entity, read again after it was locked.
         * @return False if the slug was kept, although it does not match the current values.
         */
        private fun refreshSlug(dependent: ISluggable): Boolean {
            if (isUpToDate(dependent)) return true
            if (isAssigned(dependent)) {
                // Another transaction can have refreshed the slug after a change that this session has not seen yet.
                reloadSources(dependent)
                if (isUpToDate(dependent)) return true
                if (isAssigned(dependent)) return false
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
                .forEach { reload(it, LockModeType.NONE) }
        }

        /**
         * Replaces the state of a managed entity by the stored one. Nothing is lost: the flush has written all changes.
         *
         * @param entity   The entity to read again.
         * @param lockMode [LockModeType.PESSIMISTIC_WRITE] to lock its row until the end of the transaction as well.
         * @throws OptimisticLockException if the row no longer exists. Spring turns it into an exception that
         * says "try again".
         */
        private fun reload(entity: Any, lockMode: LockModeType) {
            try {
                entityManager.refresh(entity, lockMode)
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
            reload(dependent, LockModeType.NONE)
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

        /** The order in which rows are locked: by type, then by identifier. It must not depend on the transaction. */
        private val lockOrder: Comparator<ISluggable> =
            compareBy<ISluggable> { session.persistenceContext.getEntry(it).persister.rootEntityName }
                .thenComparator { a, b -> compareIds(mappings.idOf(a), mappings.idOf(b)) }

        /**
         * Compares two identifiers of the same type.
         *
         * @param a The first identifier.
         * @param b The second identifier.
         * @return A negative number, zero or a positive number. Composite identifiers are not comparable; their text is
         * the next best order, provided that it shows their values.
         */
        private fun compareIds(a: Any?, b: Any?): Int =
            if (a is Comparable<*> && b is Comparable<*>) compareValues(a, b) else compareValues("$a", "$b")
    }

    /** Holds the logger. */
    private companion object {
        /** Reports slugs that are kept, and updates that are not followed. */
        private val logger: Log = LogFactory.getLog(SlugCascadeListener::class.java)
    }
}
