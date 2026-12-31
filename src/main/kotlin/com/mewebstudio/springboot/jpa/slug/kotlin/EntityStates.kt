/*
 * Reads the state in which Hibernate has last written an entity. Comparing it with the current state tells whether a
 * slug was generated or chosen by the application.
 */
package com.mewebstudio.springboot.jpa.slug.kotlin

import org.hibernate.Hibernate
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.persister.entity.EntityPersister

/**
 * Returns a separate instance that carries the last written state of an entity.
 *
 * [jakarta.persistence.EntityManager.find] is no help here: it returns the managed instance itself.
 *
 * @param entity The entity, or a lazy proxy for it.
 * @return The instance, or null if this session does not manage the entity or does not know its last written state.
 */
internal fun SharedSessionContractImplementor.lastWrittenState(entity: Any): Any? {
    val target = Hibernate.unproxy(entity)
    if (!persistenceContext.isEntryFor(target)) return null
    val entry = persistenceContext.getEntry(target)
    return instanceOf(entry.persister, entry.id, entry.loadedState)
}

/**
 * Creates an instance that is not managed by this session and carries a given state.
 *
 * @param persister The persister of the entity type.
 * @param id        The identifier of the new instance.
 * @param state     The property values in the order of the persister. Hibernate has none for read-only entities,
 * although the annotations in its bytecode promise otherwise.
 * @return The instance, or null if there is no state.
 */
internal fun SharedSessionContractImplementor.instanceOf(
    persister: EntityPersister,
    id: Any,
    state: Array<out Any?>?
): Any? = state?.let { values -> persister.instantiate(id, this).also { persister.setValues(it, values) } }
