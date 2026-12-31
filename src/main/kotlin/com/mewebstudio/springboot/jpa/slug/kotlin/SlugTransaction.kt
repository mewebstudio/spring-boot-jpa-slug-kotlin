/*
 * What the library has to remember within one transaction: the slugs that are about to be written, and the changes that
 * the cascade still has to follow. SlugWriteListener tells it what has been written.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import org.hibernate.event.spi.PostInsertEvent
import org.hibernate.event.spi.PostInsertEventListener
import org.hibernate.event.spi.PostUpdateEvent
import org.hibernate.event.spi.PostUpdateEventListener
import org.hibernate.persister.entity.EntityPersister
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.lang.ref.WeakReference

/**
 * What the library remembers during one Spring-managed transaction. It is registered as a synchronization only for
 * its lifetime: Spring sets it aside when the transaction is suspended and drops it on completion.
 */
internal class SlugTransaction private constructor() : TransactionSynchronization {
    /** Where the slug that an insert or update has written comes from. */
    enum class SlugOrigin {
        /** It is the slug from before the update. */
        UNCHANGED,

        /** The library generated it for this insert or update. */
        GENERATED,

        /** The application chose it for this insert or update, or the slug from before is unknown. */
        ASSIGNED
    }

    /**
     * A written change of an entity that other slugs are built from, or that has a slug itself.
     *
     * @property entity        The entity.
     * @property persister     The persister of its type.
     * @property id            Its identifier.
     * @property previousState The property values before the update, or null for a new entity or if Hibernate does not
     * know them.
     * @property slugOrigin    Who chose the slug that was written.
     * @property dependents    The dependencies on the entity that the update affects.
     */
    class PendingUpdate(
        val entity: Any,
        val persister: EntityPersister,
        val id: Any,
        val previousState: Array<out Any?>?,
        val slugOrigin: SlugOrigin,
        val dependents: List<SlugRegistry.CascadeDependency>
    )

    /**
     * The values of an entity at the time its slug was reserved. The entity itself can change until they are written.
     *
     * @param entity         The entity that is going to have the slug.
     * @property groups      Its constraint groups, see [SlugMappings.groupsOf].
     * @property isGenerated Whether the library generated the slug for this insert or update.
     */
    private class Reservation(entity: ISluggable, val groups: List<Map<String, Any?>>, val isGenerated: Boolean) {
        /** The entity. Hibernate keeps it as long as it is still to be written. */
        private val holder = WeakReference(entity)

        /**
         * Tells whether an entity has made this reservation.
         *
         * @param entity The entity.
         * @return True if it is the same instance.
         */
        fun isHeldBy(entity: ISluggable): Boolean = holder.get() === entity

        /**
         * Tells whether an entity has to do without the reserved slug.
         *
         * @param entity   The entity that wants the slug.
         * @param groups   Its constraint groups.
         * @param mappings The slug mappings of its factory.
         * @return True if another entity holds the slug and shares a constraint group. The same row can be there as two
         * instances after the persistence context was cleared; it does not compete with itself.
         */
        fun blocks(entity: ISluggable, groups: List<Map<String, Any?>>, mappings: SlugMappings): Boolean {
            val holder = holder.get() ?: return false
            if (holder === entity || this.groups.none { it in groups }) return false
            val holderId = mappings.idOf(holder)
            return holderId == null || holderId != mappings.idOf(entity)
        }
    }

    /** The reserved slugs, in lower case like the check in the database, by column. */
    private val reservations = HashMap<Pair<SlugColumn, String>, MutableList<Reservation>>()

    /** What has been written since the cascade ran last? */
    private val pendingUpdates = mutableListOf<PendingUpdate>()

    /**
     * Remembers the slug that an entity is about to be written with. Queries do not find it until then.
     *
     * The reservation holds until [release], whatever happens to the entity in the meantime. It refers to the entity
     * weakly: Hibernate keeps an entity that is still to be written, any other one never will be.
     *
     * @param entity      The entity. Nothing happens if it has no slug.
     * @param mappings    The slug mappings of its factory.
     * @param isGenerated Whether the library generated the slug for this insert or update.
     */
    fun reserve(entity: ISluggable, mappings: SlugMappings, isGenerated: Boolean) {
        val slug = mappings.slugOf(entity) ?: return
        val column = mappings.of(entity.javaClass).column
        release(entity, column, slug)
        reservations.getOrPut(column to slug.lowercase()) { mutableListOf() } +=
            Reservation(entity, mappings.groupsOf(entity), isGenerated)
    }

    /**
     * Ends the reservation of a slug that has been written: from now on queries find it.
     *
     * @param entity The entity that has made the reservation.
     * @param column The column of the slug.
     * @param slug   The slug as it was written.
     */
    fun release(entity: ISluggable, column: SlugColumn, slug: String) {
        val key = column to slug.lowercase()
        val sameSlug = reservations[key] ?: return
        sameSlug.removeIf { it.isHeldBy(entity) }
        if (sameSlug.isEmpty()) reservations -= key
    }

    /**
     * Tells whether the library generated a slug that has not been written yet.
     *
     * @param entity The entity with the slug.
     * @param column The column of the slug.
     * @param slug   The slug.
     * @return True if it did. False for a slug of the application, for no slug, and for one that has been written.
     */
    fun isGenerated(entity: ISluggable, column: SlugColumn, slug: String?): Boolean =
        slug != null && reservations[column to slug.lowercase()].orEmpty().any { it.isHeldBy(entity) && it.isGenerated }

    /**
     * Tells whether another entity of this transaction is about to be written with a slug.
     *
     * @param entity   The entity that wants the slug.
     * @param slug     The slug.
     * @param groups   The constraint groups of the entity. The slug has to be free within each of them.
     * @param mappings The slug mappings of its factory.
     * @return True if the slug is taken.
     */
    fun isReserved(
        entity: ISluggable,
        slug: String,
        groups: List<Map<String, Any?>>,
        mappings: SlugMappings
    ): Boolean = reservations[mappings.of(entity.javaClass).column to slug.lowercase()].orEmpty()
        .any { it.blocks(entity, groups, mappings) }

    /**
     * Records a change until the flush that has written it is complete.
     *
     * @param update The change.
     */
    fun add(update: PendingUpdate) {
        pendingUpdates += update
    }

    /**
     * Hands over the recorded changes and forgets them.
     *
     * @return The changes in the order in which they were written.
     */
    fun takePendingUpdates(): List<PendingUpdate> = pendingUpdates.toList().also { pendingUpdates.clear() }

    /** Gives access to the state of the current transaction. */
    companion object {
        /**
         * Returns the state of the current transaction and starts it if necessary.
         *
         * @return The state, or null outside a Spring-managed transaction: nothing would tell when to forget it.
         */
        fun current(): SlugTransaction? {
            if (!TransactionSynchronizationManager.isSynchronizationActive()) return null
            return TransactionSynchronizationManager.getSynchronizations()
                .firstNotNullOfOrNull { it as? SlugTransaction }
                ?: SlugTransaction().also(TransactionSynchronizationManager::registerSynchronization)
        }
    }
}

/**
 * Ends the reservations of slugs that Hibernate has written.
 *
 * @property mappings The slug mappings of the factory.
 */
internal class SlugWriteListener(
    private val mappings: SlugMappings
) : PostInsertEventListener, PostUpdateEventListener {
    /**
     * Releases the slug of a new row.
     *
     * @param event The insert that Hibernate has just executed.
     */
    override fun onPostInsert(event: PostInsertEvent) = release(event.entity, event.persister, event.state)

    /**
     * Releases the slug of a changed row.
     *
     * @param event The update that Hibernate has just executed.
     */
    override fun onPostUpdate(event: PostUpdateEvent) = release(event.entity, event.persister, event.state)

    /**
     * Declines calls after the commit: the reservations are gone by then.
     *
     * Hibernate 6 declares this method abstract, Hibernate 7 has a default implementation.
     *
     * @param persister The persister of the written entity type.
     * @return Always false.
     */
    override fun requiresPostCommitHandling(persister: EntityPersister): Boolean = false

    /**
     * Releases the written slug. The entity can have another one by now, whose reservation has to stay.
     *
     * @param entity    The entity that was written. Nothing happens if it has no slug.
     * @param persister The persister of its type.
     * @param state     The written values.
     */
    private fun release(entity: Any, persister: EntityPersister, state: Array<out Any?>) {
        if (entity !is ISluggable) return
        val mapping = mappings.find(entity.javaClass) ?: return
        // The written value: the entity can have another slug by now.
        val slug = mapping.slugIn(persister, state) ?: return
        SlugTransaction.current()?.release(entity, mapping.column, slug)
    }
}
