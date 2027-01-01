// The former contract for entities and providers has to keep working until it is removed in 1.0.0.
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.Transient
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestConstructor

/**
 * Keeps its slug in the property of the former interface, in a column of another name. Unique per locale only.
 *
 * @property id     Assigned by the application.
 * @property locale Part of the unique constraint.
 * @property title  The source of the slug, and part of the slugs of its issues.
 */
@Entity
@Table(name = "legacy_journals", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "url_slug"])])
@EntityListeners(SlugListener::class)
class LegacyJournal(
    @Id
    override var id: String = "",
    var locale: String = "",
    @SlugSource
    var title: String = ""
) : ISlugSupport<String>, Valued {
    /** The slug. */
    @Column(name = "url_slug", nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, locale, title)
}

/**
 * Built from a related entity.
 *
 * @property journal The related entity that the slug is built from.
 * @property title   The second part of the slug.
 */
@Entity
@Table(name = "legacy_issues")
@EntityListeners(SlugListener::class)
@SlugSource("journal.title", "title")
class LegacyIssue(
    @ManyToOne(fetch = FetchType.LAZY)
    var journal: LegacyJournal? = null,
    var title: String = ""
) : ISlugSupport<Long?>, Valued {
    /** Issued by the insert. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    override var id: Long? = null

    /** The slug. */
    @Column(unique = true, nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(journal, title)
}

/**
 * Implements the former interface and keeps the slug elsewhere: only the annotated property is persistent.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@Table(name = "brochures")
@EntityListeners(SlugListener::class)
class Brochure(
    @Id
    override var id: String = "",
    @SlugSource
    var title: String = ""
) : ISlugSupport<String>, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** The [permalink] in another form. Not persistent, so the library has to leave it alone. */
    @get:Transient
    override var slug: String?
        get() = permalink?.let { "/$it" }
        set(value) {
            permalink = value?.removePrefix("/")
        }

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Has a primitive identifier that the database issues on insert, so it has none yet when its slug is generated.
 *
 * @property title     The source of the slug.
 * @property permalink The slug.
 */
@Entity
@Table(name = "memos")
@EntityListeners(SlugListener::class)
class Memo(
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null
) : ISluggable, Valued {
    /** Issued by the insert. It is 0 until then, not null. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long = 0

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title)
}

/**
 * Proves that entities with [ISlugSupport] and providers with [ISlugProvider] behave as before, also together with the
 * new contract. Runs in a Spring Boot context against PostgreSQL, with the cascade enabled.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CascadeTestApplication::class])
class LegacySlugSupportIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    /**
     * Prefixes the slugs of the provider that it replaces, and records what it receives.
     *
     * @property next The provider that it replaces.
     */
    private class PrefixProvider(private val next: ISlugProvider) : ISlugProvider {
        /** The entities, as they were passed. */
        val entities = mutableListOf<ISlugSupport<*>>()

        /** The identifiers of the entities at that time. */
        val ids = mutableListOf<Any?>()

        /**
         * Generates a slug.
         *
         * @param entity                    The entity, or a view of it.
         * @param slug                      The base slug.
         * @param compositeConstraintFields The values of the constraint columns.
         * @return The slug of the replaced provider with a prefix.
         */
        override fun generateSlug(
            entity: ISlugSupport<*>,
            slug: String,
            compositeConstraintFields: Map<String, Any?>
        ): String {
            entities += entity
            ids += entity.id
            return "custom-" + next.generateSlug(entity, slug, compositeConstraintFields)
        }
    }

    /**
     * Decides itself within which rows a slug has to be unique.
     *
     * @property next   The provider that it replaces.
     * @property fields The values by column name that it passes on instead of the ones it receives.
     */
    private class ScopeProvider(
        private val next: ISlugProvider,
        private val fields: Map<String, Any?>
    ) : ISlugProvider {
        /**
         * Generates a slug.
         *
         * @param entity                    The entity.
         * @param slug                      The base slug.
         * @param compositeConstraintFields Not used.
         * @return The slug of the replaced provider.
         */
        override fun generateSlug(
            entity: ISlugSupport<*>,
            slug: String,
            compositeConstraintFields: Map<String, Any?>
        ): String = next.generateSlug(entity, slug, fields)
    }

    /**
     * Runs code with a former provider in place of the current one.
     *
     * @param create Creates the provider. Receives the current one.
     * @param block  The code.
     * @return The provider.
     */
    private fun <P : ISlugProvider> withFormerProvider(create: (ISlugProvider) -> P, block: () -> Unit): P {
        val previous = SlugRegistry.getSlugProvider()
        val provider = create(previous)
        SlugRegistry.setSlugProvider(provider)
        try {
            block()
        } finally {
            SlugRegistry.setSlugProvider(previous)
        }
        return provider
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `generates unique slugs and keeps manual ones`(oneTransaction: Boolean) {
        val journals = listOf(
            LegacyJournal("j-1", "en", "Hello World"),
            LegacyJournal("j-2", "tr", "Hello World"),
            LegacyJournal("j-3", "en", "Hello World"),
            LegacyJournal("j-4", "en", "Hello World").apply { slug = "my-slug" }
        )

        if (oneTransaction) inTransaction { journals.forEach(entityManager::persist) } else journals.forEach(::persist)
        assertThat(journals.map { stored(it).slug })
            .containsExactly("hello-world", "hello-world", "hello-world-2", "my-slug")

        journals.forEach { journal -> update(LegacyJournal::class.java, journal.id) { it.title = "Goodbye World" } }
        assertThat(journals.map { stored(it).slug })
            .containsExactly("goodbye-world", "goodbye-world", "goodbye-world-2", "my-slug")
    }

    /**
     * Saves journals with the same title while a [ScopeProvider] is in place.
     *
     * @param oneTransaction Whether all of them are saved in the same transaction, or each in its own.
     * @param fields         What the provider passes on.
     * @param locales        The locale of each journal.
     * @return The stored slugs in the same order.
     */
    private fun slugsWithin(oneTransaction: Boolean, fields: Map<String, Any?>, vararg locales: String): List<String?> {
        val journals = locales.mapIndexed { index, locale -> LegacyJournal("j-$index", locale, "Hello World") }
        withFormerProvider({ ScopeProvider(it, fields) }) {
            if (oneTransaction) inTransaction { journals.forEach(entityManager::persist) }
            else journals.forEach(::persist)
        }
        return journals.map { stored(it).slug }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a former provider can ask for slugs that are unique everywhere`(oneTransaction: Boolean) {
        assertThat(slugsWithin(oneTransaction, emptyMap(), "en", "tr"))
            .containsExactly("hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a former provider can ask for slugs that are unique among other rows`(oneTransaction: Boolean) {
        assertThat(slugsWithin(oneTransaction, mapOf("locale" to "en", "unknown" to 1), "tr", "en", "de"))
            .containsExactly("hello-world", "hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a field without a value from a former provider does not count`(oneTransaction: Boolean) {
        assertThat(slugsWithin(oneTransaction, mapOf("locale" to null), "en", "tr"))
            .containsExactly("hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a former provider cannot ask for slugs that a constraint forbids`(oneTransaction: Boolean) {
        assertThat(slugsWithin(oneTransaction, mapOf("locale" to "en"), "tr", "tr"))
            .containsExactly("hello-world", "hello-world-2")
    }

    @Test
    fun `a former provider can pass on a value of another numeric type`() {
        val tariffs = listOf("1.0", "2.0").mapIndexed { index, amount ->
            Tariff("t-$index", BigDecimal(amount), "Hello World")
        }

        withFormerProvider({ ScopeProvider(it, mapOf("amount" to 1)) }) {
            inTransaction { tariffs.forEach(entityManager::persist) }
        }

        assertThat(tariffs.map(::storedSlug)).containsExactly("hello-world", "hello-world")
    }

    @Test
    fun `cascades to dependents`() {
        val journal = persist(LegacyJournal("j-1", "en", "Tech"))
        val generated = persist(LegacyIssue(journal, "News"))
        val manual = persist(LegacyIssue(journal, "News").apply { slug = "my-slug" })

        update(LegacyJournal::class.java, journal.id) { it.title = "Science" }

        assertThat(listOf(journal, generated, manual).map { stored(it).slug })
            .containsExactly("science", "science-news", "my-slug")
    }

    @Test
    fun `an entity with the former interface can keep its slug in the annotated property`() {
        val brochure = persist(Brochure("b-1", "Hello World"))
        assertThat(stored(brochure).permalink).isEqualTo("hello-world")

        update(Brochure::class.java, brochure.id) { it.title = "Goodbye World" }

        assertThat(stored(brochure).permalink).isEqualTo("goodbye-world")
    }

    @Test
    fun `a former provider receives an entity with the former interface itself`() {
        val journal = LegacyJournal("j-1", "en", "Hello World")

        val provider = withFormerProvider(::PrefixProvider) { persist(journal) }

        assertThat(provider.entities).containsExactly(journal)
        assertThat(stored(journal).slug).isEqualTo("custom-hello-world")
    }

    @Test
    fun `a former provider receives a view of any other entity`() {
        val bulletin = Bulletin("b-1", "en", "Hello World")

        val provider = withFormerProvider(::PrefixProvider) { persist(bulletin) }

        val view = provider.entities.single() as SlugEntityView
        assertThat(view.entity).isSameAs(bulletin)
        assertThat(listOf(view.id, view.slug)).containsExactly("b-1", "custom-hello-world")
        view.slug = "my-slug"
        assertThat(bulletin.permalink).isEqualTo("my-slug")
    }

    @Test
    fun `the view has no identifier as long as a primitive one is still zero`() {
        val provider = withFormerProvider(::PrefixProvider) { persist(Memo("Hello World")) }

        assertThat(provider.ids).containsExactly(null as Any?)
    }

    @Test
    fun `a new provider receives the entity itself even through a former one`() {
        val seen = mutableListOf<ISluggable>()
        val previous = SlugRegistry.getSluggableProvider()
        val bulletin = Bulletin("b-1", "en", "Hello World")
        SlugRegistry.setSluggableProvider(object : ISluggableProvider {
            override fun generateSlug(
                entity: ISluggable,
                slug: String,
                compositeConstraintFields: Map<String, Any?>
            ): String {
                seen += entity
                return previous.generateSlug(entity, slug, compositeConstraintFields)
            }
        })
        try {
            withFormerProvider(::PrefixProvider) { persist(bulletin) }
        } finally {
            SlugRegistry.setSluggableProvider(previous)
        }

        assertThat(seen).containsExactly(bulletin)
        assertThat(stored(bulletin).permalink).isEqualTo("custom-hello-world")
    }
}
