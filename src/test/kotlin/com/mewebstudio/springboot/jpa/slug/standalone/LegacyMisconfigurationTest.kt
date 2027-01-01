// The former contract can be mixed with the new one until it is removed in 1.0.0, but not in every way.
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.standalone

import com.mewebstudio.springboot.jpa.slug.kotlin.ISlugSupport
import com.mewebstudio.springboot.jpa.slug.kotlin.ISluggable
import com.mewebstudio.springboot.jpa.slug.kotlin.Slug
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugField
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugListener
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugSource
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.Transient
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.annotations.Formula
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.data.jpa.domain.support.AuditingEntityListener

/**
 * Marks a property next to the persistent one of [ISlugSupport].
 *
 * @property id        Assigned by the application.
 * @property slug      Persistent as well, so it is unclear which one counts.
 * @property permalink The marked property.
 */
@Entity
@EntityListeners(SlugListener::class)
class TwoPersistentSlugs(
    @Id
    override var id: String = "",
    override var slug: String? = null,
    @Slug
    var permalink: String? = null
) : ISlugSupport<String>

/**
 * Uses the former annotation, for an entity with the new one.
 *
 * @property id        Assigned by the application.
 * @property name      The source of the slug.
 * @property permalink The slug.
 */
@MappedSuperclass
abstract class LegacyNamed(
    @Id
    var id: String = "",
    @SlugField
    var name: String = "",
    @Slug
    var permalink: String? = null
)

/** Uses the new annotation, and inherits the former one. */
@Entity
@EntityListeners(SlugListener::class)
@SlugSource("name")
class TwoSourceAnnotations : LegacyNamed(), ISluggable

/**
 * Implements the former interface, but does not mention the listener.
 *
 * @property id   Assigned by the application.
 * @property slug The slug.
 */
@Entity
class LegacyWithoutListener(
    @Id
    override var id: String = "",
    override var slug: String? = null
) : ISlugSupport<String>

/**
 * Implements the former interface, and has only a listener that cannot provide the slug.
 *
 * @property id   Assigned by the application.
 * @property slug The slug.
 */
@Entity
@EntityListeners(AuditingEntityListener::class)
class LegacyWithAuditing(
    @Id
    override var id: String = "",
    override var slug: String? = null
) : ISlugSupport<String>

/**
 * Implements the former interface, and declares the current one itself.
 *
 * @property id   Assigned by the application.
 * @property slug The slug.
 */
@Entity
class LegacyAndSluggable(
    @Id
    override var id: String = "",
    override var slug: String? = null
) : ISlugSupport<String>, ISluggable

/**
 * Implements the former interface, with the new annotation for the slug.
 *
 * @property id   Assigned by the application.
 * @property slug The slug.
 */
@Entity
class LegacyWithSlug(
    @Id
    override var id: String = "",
    @Slug
    override var slug: String? = null
) : ISlugSupport<String>

/**
 * Implements the former interface, with the new annotation for the source.
 *
 * @property id   Assigned by the application.
 * @property slug The slug and its own source.
 */
@Entity
class LegacyWithSource(
    @Id
    override var id: String = "",
    @SlugSource
    override var slug: String? = null
) : ISlugSupport<String>

/**
 * Implements the former interface with a slug that is not persistent, and has the new annotation for the source.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class LegacyWithSourceOnly(
    @Id
    override var id: String = "",
    @SlugSource
    var title: String = ""
) : ISlugSupport<String> {
    /** Not persistent. */
    @Transient
    override var slug: String? = null
}

/**
 * Uses the former annotation without an interface. Nothing is saved as an instance of it.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
abstract class LegacyOutline(
    @Id
    var id: String = "",
    @SlugField
    var title: String = ""
)

/**
 * Implements the former interface, and computes a value in the database.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class LegacyWithFormula(
    @Id
    override var id: String = "",
    @SlugField
    var title: String = "",
    override var slug: String? = null
) : ISlugSupport<String> {
    /** Computed in every query. There is no column for it. */
    @Formula("upper(title)")
    var heading: String? = null
}

/**
 * Implements the former interface with a slug that Hibernate reads, but never writes.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class LegacyWithReadOnlySlug(
    @Id
    override var id: String = "",
    @SlugField
    var title: String = "",
    @Column(insertable = false, updatable = false)
    override var slug: String? = null
) : ISlugSupport<String>

/** Proves that wrong mixtures of the former and the new contract stop the application from starting. */
@ExtendWith(OutputCaptureExtension::class)
class LegacyMisconfigurationTest {
    @Test
    fun `rejects a marked property next to a persistent slug of the former interface`() {
        assertStartFails(
            TwoPersistentSlugs::class.java,
            message = "{} has two properties for its slug: 'permalink' is marked with @Slug, and 'slug' of " +
                "ISlugSupport is persistent as well"
        )
    }

    @Test
    fun `rejects the former annotation next to the new one`() {
        assertStartFails(
            TwoSourceAnnotations::class.java,
            message = "{} uses both @SlugSource and the deprecated @SlugField: keep only @SlugSource"
        )
    }

    @ParameterizedTest
    @ValueSource(classes = [LegacyAndSluggable::class, LegacyWithSlug::class, LegacyWithSource::class])
    fun `rejects a missing listener as soon as the entity uses something new`(entity: Class<*>) {
        assertStartFails(entity, message = WITHOUT_LISTENER)
    }

    @Test
    fun `rejects a slug that is not persistent as soon as the entity uses something new`() {
        assertStartFails(
            LegacyWithSourceOnly::class.java,
            message = "{} implements ISluggable, but has no property for the slug: mark one with @Slug"
        )
    }

    @Test
    fun `starts with a former entity although Hibernate calls no listeners`(output: CapturedOutput) {
        withSessionFactory(LegacyWithoutListener::class.java, settings = CALLBACKS_DISABLED) { }

        assertThat(output.setupWarningsFor(LegacyWithoutListener::class.java)).containsExactly(
            "{} implements the deprecated ISlugSupport, but hibernate.jpa_callbacks.enabled is false, so Hibernate " +
                "does not call SlugListener. As in 0.1.8, no slug is generated for it, and a slug that the " +
                "application sets is kept. 1.0.0 will reject it: remove that setting, or remove the interface if " +
                "the application sets all slugs"
        )
    }

    @Test
    fun `starts with a former entity that has only a listener of a framework`(output: CapturedOutput) {
        withSessionFactory(LegacyWithAuditing::class.java) { }

        assertThat(output.setupWarningsFor(LegacyWithAuditing::class.java)).containsExactly(
            "{} implements the deprecated ISlugSupport, but SlugListener is not registered for it. As in 0.1.8, no " +
                "slug is generated for it, and a slug that the application sets is kept. 1.0.0 will reject it: add " +
                "@EntityListeners(SlugListener::class) to the class, or remove the interface if the application " +
                "sets all slugs"
        )
    }

    @Test
    fun `starts with a former entity that has a computed property`(output: CapturedOutput) {
        val properties = withSessionFactory(LegacyWithFormula::class.java) { factory ->
            factory.metamodel.entity(LegacyWithFormula::class.java).attributes.map { it.name }
        }

        assertThat(properties).contains(LegacyWithFormula::slug.name, LegacyWithFormula::heading.name)
        assertThat(output.setupWarningsFor(LegacyWithFormula::class.java)).isEmpty()
    }

    @Test
    fun `starts with a former entity whose slug is never written`(output: CapturedOutput) {
        withSessionFactory(LegacyWithReadOnlySlug::class.java) { }

        assertThat(output.setupWarningsFor(LegacyWithReadOnlySlug::class.java)).containsExactly(
            "The slug of {} would never be stored: its property 'slug' is mapped with insertable = false and " +
                "updatable = false. As in 0.1.8, slugs are generated for it, but exist only in memory. 1.0.0 will " +
                "reject it: remove one of the two"
        )
    }

    @Test
    fun `does not warn about an abstract entity`(output: CapturedOutput) {
        withSessionFactory(LegacyOutline::class.java) { }

        assertThat(output.setupWarningsFor(LegacyOutline::class.java)).isEmpty()
    }
}
