package com.mewebstudio.springboot.jpa.slug.standalone

import com.mewebstudio.springboot.jpa.slug.kotlin.ISluggable
import com.mewebstudio.springboot.jpa.slug.kotlin.Slug
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugListener
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugSource
import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.Embedded
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.ExcludeDefaultListeners
import jakarta.persistence.ExcludeSuperclassListeners
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PostPersist
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Transient
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.annotations.Formula
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.jpa.event.spi.CallbackType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import kotlin.reflect.KClass
import kotlin.reflect.jvm.javaType

/** The message for an entity that never gets a slug, because nothing calls the listener for it. */
internal const val WITHOUT_LISTENER = "{} implements ISluggable, but SlugListener is not registered for it: " +
    "add @EntityListeners(SlugListener::class) to the class"

/** The message for an entity that would get a slug if Hibernate called the listener. */
internal const val WITHOUT_CALLBACKS = "{} implements ISluggable, but hibernate.jpa_callbacks.enabled is false, so " +
    "Hibernate does not call SlugListener: remove that setting"

/**
 * Provides everything but the slug, so that the entities below are wrong in one respect only.
 *
 * @property id Assigned by the application.
 */
@MappedSuperclass
@EntityListeners(SlugListener::class)
abstract class Identified(
    @Id
    var id: String = ""
) : ISluggable

/**
 * Marks two properties.
 *
 * @property permalink The one marked property.
 * @property alias     The other marked property.
 */
@Entity
class TwoSlugs(
    @Slug
    var permalink: String? = null,
    @Slug
    var alias: String? = null
) : Identified()

/**
 * Marks a property that its entities inherit.
 *
 * @property permalink The slug.
 */
@MappedSuperclass
abstract class WithPermalink(
    @Slug
    var permalink: String? = null
) : Identified()

/**
 * Marks a second property next to the inherited one.
 *
 * @property alias The second marked property.
 */
@Entity
class TwoSlugsInHierarchy(
    @Slug
    var alias: String? = null
) : WithPermalink()

/**
 * Marks a property that is not a text.
 *
 * @property number A number cannot be a slug.
 */
@Entity
class NumericSlug(
    @Slug
    var number: Long? = null
) : Identified()

/**
 * Marks a property that is not persistent.
 *
 * @property permalink There is no column for it.
 */
@Entity
class TransientSlug(
    @Slug
    @Transient
    var permalink: String? = null
) : Identified()

/**
 * Marks its identifier.
 *
 * @property code The identifier must not change, a slug can.
 */
@Entity
class SlugAsIdentifier(
    @Id
    @Slug
    var code: String = ""
) : ISluggable

/**
 * Marks a property, but is not an entity.
 *
 * @property permalink The slug.
 */
@Embeddable
class Address(
    @Slug
    var permalink: String? = null
)

/**
 * Hides the marked property in an embedded object.
 *
 * @property address The embedded object.
 */
@Entity
class SlugInEmbeddedObject(
    @Embedded
    var address: Address? = null
) : Identified()

/**
 * Marks a property, but does not implement [ISluggable].
 *
 * @property id        Assigned by the application.
 * @property permalink The marked property.
 */
@Entity
@EntityListeners(SlugListener::class)
class SlugWithoutInterface(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
)

/**
 * Has a source for a slug, but does not implement [ISluggable].
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class SourceWithoutInterface(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = ""
)

/** Has a source for a slug, but no property for it. */
@Entity
@SlugSource("id")
class WithoutSlug : Identified()

/**
 * Does not mention the listener.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
class WithoutListener(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable

/** Listens to changes of an entity for reasons that have nothing to do with slugs. */
class OtherListener {
    /**
     * Does nothing.
     *
     * @param entity Not used.
     */
    @PreUpdate
    fun handle(entity: Any) = Unit
}

/**
 * Has another listener, which could call the one for slugs.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
@EntityListeners(OtherListener::class)
class WithOtherListener(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable

/** Listens to an entity when it is too late for a slug. */
class LateListener {
    /**
     * Does nothing.
     *
     * @param entity Not used.
     */
    @PostPersist
    fun handle(entity: Any) = Unit
}

/**
 * Has another listener, which cannot provide the slug.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
@EntityListeners(LateListener::class)
class WithLateListener(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable

/**
 * Has callbacks of its own, but no listener.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
class WithOwnCallbacks(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable {
    /** Does nothing. */
    @PrePersist
    @PreUpdate
    fun touch() = Unit
}

/**
 * Uses nothing of the library.
 *
 * @property id Assigned by the application.
 */
@Entity
class Unrelated(
    @Id
    var id: String = ""
)

/** Excludes the listener that it inherits. */
@Entity
@ExcludeSuperclassListeners
class WithExcludedListener : WithPermalink()

/** Excludes the listener that a mapping file declares for all entities. */
@Entity
@ExcludeDefaultListeners
class WithExcludedDefaultListener(
    /** Assigned by the application. */
    @Id
    var id: String = "",
    /** The slug. */
    @Slug
    var permalink: String? = null
) : ISluggable

/**
 * An entity whose subclass inherits the listener.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class Parent(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable

/** Inherits everything from another entity. */
@Entity
class Child : Parent()

/**
 * Leaves the rest to its subclasses: nothing is ever saved as an instance of an abstract entity.
 *
 * @property id Assigned by the application.
 */
@Entity
abstract class Outline(
    @Id
    var id: String = ""
) : ISluggable

/**
 * Has what [Outline] lacks.
 *
 * @property permalink The slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class Completed(
    @Slug
    var permalink: String? = null
) : Outline()

/**
 * Has nothing wrong.
 *
 * @property title The source of the slug.
 */
@Entity
class Correct(
    @SlugSource
    var title: String = ""
) : WithPermalink()

/**
 * Computes a value in the database, next to a slug.
 *
 * @property title The source of the slug.
 */
@Entity
class WithFormula(
    @SlugSource
    var title: String = ""
) : WithPermalink() {
    /** Computed in every query. There is no column for it. */
    @Formula("upper(title)")
    var heading: String? = null
}

/**
 * Computes a value in the database, and has nothing to do with slugs.
 *
 * @property id Assigned by the application.
 */
@Entity
class UnrelatedWithFormula(
    @Id
    var id: String = ""
) {
    /** Computed in every query. It has the name that the property for the slug used to have. */
    @Formula("upper(id)")
    var slug: String? = null
}

/** Marks a value that is computed in the database. */
@Entity
class SlugAsFormula : Identified() {
    /** There is no column for it. */
    @Slug
    @Formula("lower(id)")
    var permalink: String? = null
}

/**
 * Marks a property that Hibernate reads, but never writes.
 *
 * @property permalink The slug would be lost.
 */
@Entity
class ReadOnlySlug(
    @Slug
    @Column(insertable = false, updatable = false)
    var permalink: String? = null
) : Identified()

/**
 * Has a slug that is stored on insert, and stays as it is.
 *
 * @property permalink The slug.
 */
@Entity
class PermanentSlug(
    @Slug
    @Column(updatable = false)
    var permalink: String? = null
) : Identified()

/**
 * Proves that a slug that cannot work stops the application from starting, with a message that names the entity and the
 * reason. Runs without Spring and without a database.
 */
@ExtendWith(OutputCaptureExtension::class)
class SlugMisconfigurationTest {
    @Test
    fun `accepts one annotated property`() {
        assertThat(propertiesOf(Correct::class.java))
            .containsExactlyInAnyOrder(Correct::id.name, Correct::title.name, Correct::permalink.name)
    }

    @ParameterizedTest
    @MethodSource("misconfigurations")
    fun `fails at start-up`(entity: KClass<*>, message: String) {
        assertStartFails(entity.java, message = message)
    }

    @Test
    fun `accepts computed properties next to the slug and elsewhere`() {
        assertThat(propertiesOf(WithFormula::class.java, UnrelatedWithFormula::class.java)).containsExactlyInAnyOrder(
            WithFormula::id.name, WithFormula::title.name, WithFormula::permalink.name, WithFormula::heading.name
        )
        assertThat(propertiesOf(UnrelatedWithFormula::class.java, WithFormula::class.java))
            .containsExactlyInAnyOrder(UnrelatedWithFormula::id.name, UnrelatedWithFormula::slug.name)
    }

    @Test
    fun `accepts a slug that is only written on insert`() {
        assertThat(propertiesOf(PermanentSlug::class.java))
            .containsExactlyInAnyOrder(PermanentSlug::id.name, PermanentSlug::permalink.name)
    }

    @Test
    fun `accepts a listener that is declared for a parent entity`() {
        assertThat(entitiesOf(Parent::class.java, Child::class.java)).containsExactlyInAnyOrder("Parent", "Child")
    }

    @Test
    fun `lets subclasses complete an abstract entity`() {
        assertThat(propertiesOf(Completed::class.java, Outline::class.java))
            .containsExactlyInAnyOrder(Completed::id.name, Completed::permalink.name)
    }

    @Test
    fun `accepts a listener that a mapping file declares for the entity`() {
        assertThat(entitiesOf(WithoutListener::class.java, mapping = mappingOf(WithoutListener::class.java, "")))
            .containsExactly("WithoutListener")
    }

    @Test
    fun `warns if a mapping file leaves the listener without one of its callbacks`(output: CapturedOutput) {
        val callbacks = "<pre-persist method-name='handle'/>"
        // Hibernate 6 then ignores the annotations of the listener, Hibernate 7 does not
        val missing = withSessionFactory(Unrelated::class.java, mapping = mappingOf(Unrelated::class.java, callbacks)) {
            val registry = it.unwrap(SessionFactoryImplementor::class.java).eventEngine.callbackRegistry
            listOf(CallbackType.PRE_PERSIST, CallbackType.PRE_UPDATE)
                .filterNot { type -> registry.hasRegisteredCallbacks(Unrelated::class.java, type) }
        }

        entitiesOf(WithoutListener::class.java, mapping = mappingOf(WithoutListener::class.java, callbacks))

        val warning = "SlugListener is registered for {}, but not for $missing, so nothing generates its slug at " +
            "that point. If an orm.xml declares the listener, remove <pre-persist> and <pre-update> from its " +
            "<entity-listener>: Hibernate 6 ignores the annotations of the listener otherwise"
        assertThat(output.setupWarningsFor(WithoutListener::class.java))
            .isEqualTo(if (missing.isEmpty()) emptyList() else listOf(warning))
    }

    @Test
    fun `warns if only another listener can generate the slug`(output: CapturedOutput) {
        entitiesOf(WithOtherListener::class.java)

        assertThat(output.setupWarningsFor(WithOtherListener::class.java)).containsExactly(
            "{} has a slug, but SlugListener is not registered for it, only [${OtherListener::class.java.name}]. It " +
                "gets a slug only if one of them calls SlugListener. To make that explicit, add " +
                "@EntityListeners(SlugListener::class) to the class"
        )
    }

    @Test
    fun `does not warn about a correct entity`(output: CapturedOutput) {
        entitiesOf(Correct::class.java, Parent::class.java, Child::class.java, Unrelated::class.java)

        assertThat(output.lines().filter { "SlugRequirements" in it }).isEmpty()
    }

    @Test
    fun `fails if Hibernate calls no listeners at all`() {
        assertStartFails(Correct::class.java, message = WITHOUT_CALLBACKS, settings = CALLBACKS_DISABLED)
        assertStartFails(WithOtherListener::class.java, message = WITHOUT_CALLBACKS, settings = CALLBACKS_DISABLED)
        withSessionFactory(Unrelated::class.java, settings = CALLBACKS_DISABLED) { }
    }

    @Test
    fun `accepts a listener that a mapping file declares for all entities, unless one excludes it`() {
        val mapping = """
            <persistence-unit-metadata><persistence-unit-defaults>
                <entity-listeners>$LISTENER</entity-listener></entity-listeners>
            </persistence-unit-defaults></persistence-unit-metadata>
        """

        assertThat(entitiesOf(WithoutListener::class.java, mapping = mapping)).containsExactly("WithoutListener")
        assertThatThrownBy { entitiesOf(WithExcludedDefaultListener::class.java, mapping = mapping) }
            .hasStackTraceContaining("SlugListener is not registered for it: add")
    }

    /**
     * Declares the listener for an entity in a mapping file.
     *
     * @param entity    The entity class.
     * @param callbacks The callback elements of the listener, or nothing to leave them to its annotations.
     * @return The content of the file.
     */
    private fun mappingOf(entity: Class<*>, callbacks: String): String = """
        <entity class="${entity.name}" access="FIELD">
            <entity-listeners>$LISTENER$callbacks</entity-listener></entity-listeners>
        </entity>
    """

    /**
     * Starts Hibernate and returns the entities that it knows.
     *
     * @param entities The entity classes.
     * @param mapping  The content of a mapping file, or null for none.
     * @return The names of the entities.
     */
    private fun entitiesOf(vararg entities: Class<*>, mapping: String? = null): List<String> =
        withSessionFactory(*entities, mapping = mapping) { factory -> factory.metamodel.entities.map { it.name } }

    /**
     * Starts Hibernate and returns what it maps of an entity.
     *
     * @param entity The entity class.
     * @param others The other entity classes that it needs.
     * @return The names of its persistent properties, inherited ones included.
     */
    private fun propertiesOf(entity: Class<*>, vararg others: Class<*>): List<String> =
        withSessionFactory(entity, *others) { factory ->
            factory.metamodel.entity(entity).attributes.map { it.name }
        }

    /** Holds the cases. */
    companion object {
        /** Opens the element that declares the listener in a mapping file. */
        private val LISTENER = "<entity-listener class='${SlugListener::class.java.name}'>"

        /** The message for an entity that uses an annotation, but not the interface. */
        private const val WITHOUT_INTERFACE =
            "{} uses @Slug or @SlugSource, but does not implement ISluggable: add the interface to the class"

        /**
         * The wrong entities.
         *
         * @return Each entity with the message that it has to cause. The name of the entity replaces `{}`.
         */
        @JvmStatic
        fun misconfigurations(): List<Arguments> = listOf(
            arguments(
                TwoSlugs::class,
                "{} has more than one property marked with @Slug: " +
                    "[${TwoSlugs::alias.name}, ${TwoSlugs::permalink.name}]"
            ),
            arguments(
                TwoSlugsInHierarchy::class,
                "{} has more than one property marked with @Slug: " +
                    "[${TwoSlugsInHierarchy::alias.name}, ${TwoSlugsInHierarchy::permalink.name}]"
            ),
            arguments(
                NumericSlug::class,
                "@Slug on '${NumericSlug::number.name}' of {} is not possible: it has to be a String, " +
                    "but is a java.lang.Long"
            ),
            arguments(
                TransientSlug::class,
                "@Slug on '${TransientSlug::permalink.name}' of {} is not possible: " +
                    "it is not a persistent property with a column of its own, or it is the identifier"
            ),
            arguments(
                SlugAsFormula::class,
                "@Slug on '${SlugAsFormula::permalink.name}' of {} is not possible: " +
                    "it is not a persistent property with a column of its own, or it is the identifier"
            ),
            arguments(
                ReadOnlySlug::class,
                "The slug of {} would never be stored: its property '${ReadOnlySlug::permalink.name}' is mapped with " +
                    "insertable = false and updatable = false. Remove one of the two"
            ),
            arguments(
                SlugAsIdentifier::class,
                "@Slug on '${SlugAsIdentifier::code.name}' of {} is not possible: " +
                    "it is not a persistent property with a column of its own, or it is the identifier"
            ),
            arguments(
                SlugInEmbeddedObject::class,
                "@Slug on [${Address::permalink.name}] of " +
                    "${SlugInEmbeddedObject::address.returnType.javaType.typeName} is not possible: " +
                    "{} has to declare its slug itself, not in an embedded object"
            ),
            arguments(SlugWithoutInterface::class, WITHOUT_INTERFACE),
            arguments(SourceWithoutInterface::class, WITHOUT_INTERFACE),
            arguments(
                WithoutSlug::class,
                "{} implements ISluggable, but has no property for the slug: mark one with @Slug"
            ),
            arguments(WithoutListener::class, WITHOUT_LISTENER),
            arguments(WithOwnCallbacks::class, WITHOUT_LISTENER),
            arguments(WithLateListener::class, WITHOUT_LISTENER),
            arguments(WithExcludedListener::class, WITHOUT_LISTENER)
        )
    }
}
