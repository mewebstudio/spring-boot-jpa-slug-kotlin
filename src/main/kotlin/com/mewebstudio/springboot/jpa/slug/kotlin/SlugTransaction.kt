/*
 * What the library has to remember within one transaction: the slugs that are about to be written, and the changes that
 * the cascade still has to follow. SlugWriteListener tells it what has been written.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.event.spi.AutoFlushEvent
import org.hibernate.event.spi.AutoFlushEventListener
import org.hibernate.event.spi.MergeContext
import org.hibernate.event.spi.MergeEvent
import org.hibernate.event.spi.MergeEventListener
import org.hibernate.event.spi.PersistContext
import org.hibernate.event.spi.PersistEvent
import org.hibernate.event.spi.PersistEventListener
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
     * @property slug        The slug as the entity has it. For the check of uniqueness, the case of letters makes no
     * difference; it does for the question of who chose the slug.
     * @property groups      Its constraint groups, see [SlugMappings.groupsOf].
     * @property isGenerated Whether the library generated the slug for this insert or update.
     */
    private class Reservation(
        entity: ISluggable,
        val slug: String,
        val groups: List<ConstraintGroup>,
        val isGenerated: Boolean
    ) {
        /** The entity. Hibernate keeps it as long as it is still to be written. */
        private val holder = WeakReference(entity)

        /** The session that is going to write the entity, or null as long as that is unknown. */
        private var session: SharedSessionContractImplementor? = null

        /**
         * Whether the slug can still be written. That is no longer the case if the application has cleared the
         * persistence context, or detached the entity from it. If the session is unknown, the slug counts as pending.
         */
        val isPending: Boolean
            get() {
                val entity = holder.get() ?: return false
                val session = session ?: return true
                return session.isOpenOrWaitingForAutoClose && session.persistenceContext.isEntryFor(entity)
            }

        /**
         * Notes the session that is going to write the entity.
         *
         * @param session A session.
         * @return False if it does not manage the entity.
         */
        fun assignTo(session: SharedSessionContractImplementor): Boolean {
            val entity = holder.get() ?: return true
            if (!session.persistenceContext.isEntryFor(entity)) return false
            this.session = session
            return true
        }

        /**
         * Tells whether an entity has made this reservation.
         *
         * @param entity The entity.
         * @return True if it is the same instance.
         */
        fun isHeldBy(entity: ISluggable): Boolean = holder.get() === entity

        /**
         * Returns the entity that holds the slug, if it is a rival of another one.
         *
         * @param entity   The entity that wants the slug.
         * @param mappings The slug mappings of its factory.
         * @return The holder, or null if nothing is going to be written, or if it is the same entity. The same row can
         * be there as two instances after the persistence context was cleared; it does not compete with itself.
         */
        fun rivalOf(entity: ISluggable, mappings: SlugMappings): ISluggable? {
            val holder = holder.get() ?: return null
            if (holder === entity || !isPending) return null
            val holderId = mappings.idOf(holder)
            return holder.takeIf { holderId == null || holderId != mappings.idOf(entity) }
        }
    }

    /** The reserved slugs, in lower case like the check in the database, by column. */
    private val reservations = HashMap<Pair<SlugColumn, String>, MutableList<Reservation>>()

    /** The reservations whose session is not known yet, see [assignTo]. */
    private val unassigned = mutableListOf<Reservation>()

    /** The changes that have been written since the last run of the cascade. */
    private val pendingUpdates = mutableListOf<PendingUpdate>()

    /**
     * Remembers the slug that an entity is about to be written with. Queries do not find it until then.
     *
     * The reservation holds until [release], even if the entity gets another slug in the meantime, or until its session
     * no longer manages the entity. It refers to the entity weakly: Hibernate keeps an entity that is still to be
     * written, any other one never will be.
     *
     * @param entity      The entity. Nothing happens if it has no slug.
     * @param mappings    The slug mappings of its factory.
     * @param isGenerated Whether the library generated the slug for this insert or update.
     */
    fun reserve(entity: ISluggable, mappings: SlugMappings, isGenerated: Boolean) {
        val slug = mappings.slugOf(entity) ?: return
        val column = mappings.of(entity.javaClass).column
        release(entity, column, slug)
        val reservation = Reservation(entity, slug, mappings.groupsOf(entity), isGenerated)
        reservations.getOrPut(column to slug.lowercase()) { mutableListOf() } += reservation
        unassigned += reservation
    }

    /**
     * Notes which session is going to write the slugs that have been reserved lately. An entity listener does not learn
     * that: it is called before a new entity belongs to a session.
     *
     * @param session The session that has just accepted new entities, or checked the managed ones for changes.
     */
    fun assignTo(session: SharedSessionContractImplementor) {
        unassigned.removeIf { it.assignTo(session) }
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
     * @return True if it did. False for a slug of the application, even if only the case of its letters differs, for no
     * slug, and for one that has been written.
     */
    fun isGenerated(entity: ISluggable, column: SlugColumn, slug: String?): Boolean =
        generatedReservationOf(entity, column, slug) != null

    /**
     * Tells whether the library generated a slug for an insert or update that the application has discarded since then.
     * Another entity can have the slug by now.
     *
     * @param entity The entity with the slug.
     * @param column The column of the slug.
     * @param slug   The slug.
     * @return True if the slug is no longer of use. False whenever [isGenerated] is.
     */
    fun isDiscarded(entity: ISluggable, column: SlugColumn, slug: String?): Boolean =
        generatedReservationOf(entity, column, slug)?.isPending == false

    /**
     * Finds the reservation of a slug that the library generated.
     *
     * @param entity The entity with the slug.
     * @param column The column of the slug.
     * @param slug   The slug.
     * @return The reservation, or null if there is none.
     */
    private fun generatedReservationOf(entity: ISluggable, column: SlugColumn, slug: String?): Reservation? =
        slug?.let { reservations[column to it.lowercase()] }
            ?.firstOrNull { it.isHeldBy(entity) && it.isGenerated && it.slug == slug }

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
        groups: List<ConstraintGroup>,
        mappings: SlugMappings
    ): Boolean = reservationsOf(entity, slug, mappings).any { reservation ->
        reservation.groups.any { held -> groups.any(held::matches) } && reservation.rivalOf(entity, mappings) != null
    }

    /**
     * Tells whether another entity of this transaction is about to be written with a slug and with certain values.
     *
     * @param entity     The entity that wants the slug.
     * @param slug       The slug.
     * @param conditions The values by column name. Without any, every other entity with the slug counts.
     * @param mappings   The slug mappings of its factory.
     * @return True if the slug is taken.
     */
    fun isReservedWithin(
        entity: ISluggable,
        slug: String,
        conditions: Map<String, Any?>,
        mappings: SlugMappings
    ): Boolean = reservationsOf(entity, slug, mappings)
        .mapNotNull { it.rivalOf(entity, mappings) }
        .any { mappings.groupOf(it, conditions.keys).contains(conditions) }

    /**
     * Finds the reservations of a slug in the column of an entity.
     *
     * @param entity   The entity.
     * @param slug     The slug.
     * @param mappings The slug mappings of its factory.
     * @return All reservations, including the one of the entity itself.
     */
    private fun reservationsOf(entity: ISluggable, slug: String, mappings: SlugMappings): List<Reservation> =
        reservations[mappings.of(entity.javaClass).column to slug.lowercase()].orEmpty()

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
 * Tells the current transaction which session is going to write the slugs that have been reserved. The transaction can
 * then notice if the application clears that session instead.
 */
internal object SlugSessionListener : PersistEventListener, MergeEventListener, AutoFlushEventListener {
    /**
     * Notes the session of a new entity.
     *
     * @param event The event that Hibernate has handled.
     */
    override fun onPersist(event: PersistEvent) = assignTo(event.session)

    /**
     * Notes the session of a new entity that another one refers to.
     *
     * @param event          The event that Hibernate has handled.
     * @param createdAlready Not used.
     */
    override fun onPersist(event: PersistEvent, createdAlready: PersistContext) = assignTo(event.session)

    /**
     * Notes the session of a new entity that was merged.
     *
     * @param event The event that Hibernate has handled.
     */
    override fun onMerge(event: MergeEvent) = assignTo(event.session)

    /**
     * Notes the session of a new entity that was merged together with another one.
     *
     * @param event         The event that Hibernate has handled.
     * @param copiedAlready Not used.
     */
    override fun onMerge(event: MergeEvent, copiedAlready: MergeContext) = assignTo(event.session)

    /**
     * Notes the session of changed entities. Hibernate raises this event before every query. It has called
     * [SlugListener] for these entities by then, even if it writes nothing.
     *
     * @param event The flush, or the decision against it.
     */
    override fun onAutoFlush(event: AutoFlushEvent) = assignTo(event.session)

    /**
     * Passes a session on to the current transaction.
     *
     * @param session The session.
     */
    private fun assignTo(session: SharedSessionContractImplementor) {
        SlugTransaction.current()?.assignTo(session)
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
