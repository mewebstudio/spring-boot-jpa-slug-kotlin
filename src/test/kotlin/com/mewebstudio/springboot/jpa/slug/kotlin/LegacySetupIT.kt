// What started with 0.1.8 has to start until 1.0.0, even if it cannot get slugs.
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.kotlin

import com.mewebstudio.springboot.jpa.slug.standalone.OtherListener
import com.mewebstudio.springboot.jpa.slug.standalone.setupWarningsFor
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.Transient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestConstructor

/**
 * Has everything but the listener.
 *
 * @property id       Assigned by the application.
 * @property category The related entity that the slug would be built from.
 * @property title    The second part of the slug.
 * @property slug     The slug.
 */
@Entity
@Table(name = "legacy_unheard")
@SlugField("category.name", "title")
class LegacyUnheard(
    @Id
    override var id: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = "",
    override var slug: String? = null
) : ISlugSupport<String>, Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, category, title)
}

/**
 * Has a listener, but not the one for slugs.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "legacy_misheard")
@EntityListeners(OtherListener::class)
class LegacyMisheard(
    @Id
    override var id: String = "",
    @SlugField
    var title: String = "",
    override var slug: String? = null
) : ISlugSupport<String>, Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Has everything but an interface.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "legacy_unmarked")
@EntityListeners(SlugListener::class)
class LegacyUnmarked(
    @Id
    var id: String = "",
    @SlugField
    var title: String = "",
    var slug: String? = null
) : Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Has neither an interface nor the listener.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "legacy_bare")
class LegacyBare(
    @Id
    var id: String = "",
    @SlugField
    var title: String = "",
    var slug: String? = null
) : Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Stores its slug in a property that only the interface knows about.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@Table(name = "legacy_forwarding")
@EntityListeners(SlugListener::class)
class LegacyForwarding(
    @Id
    override var id: String = "",
    @SlugField
    var title: String = ""
) : ISlugSupport<String>, Valued {
    /** Holds the slug. */
    @Column(nullable = false)
    var permalink: String? = null

    /** Reads and sets the [permalink]. */
    @get:Transient
    override var slug: String?
        get() = permalink
        set(value) {
            permalink = value
        }

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Has a slug that is not stored at all.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@Table(name = "legacy_transient")
@EntityListeners(SlugListener::class)
class LegacyTransient(
    @Id
    override var id: String = "",
    @SlugField
    var title: String = ""
) : ISlugSupport<String>, Valued {
    /** The slug. */
    @Transient
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Proves that entities that 0.1.8 accepted still start and behave the same, with a warning if something is missing. The
 * expected slugs are the ones of 0.1.8. Runs in a Spring Boot context against PostgreSQL, with the cascade enabled.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 * @property slugs             Tells whether a slug exists.
 */
@ExtendWith(OutputCaptureExtension::class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CascadeTestApplication::class])
class LegacySetupIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate,
    private val slugs: SlugAutoConfiguration
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `starts with one warning per entity`(output: CapturedOutput) {
        val unmarked = "{} uses the deprecated @SlugField, but implements neither ISluggable nor ISlugSupport. As in " +
            "0.1.8, no slug is generated for it. 1.0.0 will reject it: implement ISluggable and mark the property " +
            "for the slug with @Slug, or remove @SlugField"

        assertThat(output.setupWarningsFor(LegacyUnheard::class.java)).containsExactly(
            "{} implements the deprecated ISlugSupport, but SlugListener is not registered for it. As in 0.1.8, no " +
                "slug is generated for it, and a slug that the application sets is kept. 1.0.0 will reject it: add " +
                "@EntityListeners(SlugListener::class) to the class, or remove the interface if the application " +
                "sets all slugs"
        )
        assertThat(output.setupWarningsFor(LegacyMisheard::class.java)).containsExactly(
            "{} has a slug, but SlugListener is not registered for it, only [${OtherListener::class.java.name}]. It " +
                "gets a slug only if one of them calls SlugListener. To make that explicit, add " +
                "@EntityListeners(SlugListener::class) to the class"
        )
        assertThat(output.setupWarningsFor(LegacyUnmarked::class.java)).containsExactly(unmarked)
        assertThat(output.setupWarningsFor(LegacyBare::class.java)).containsExactly(unmarked)
        assertThat(output.setupWarningsFor(LegacyForwarding::class.java)).containsExactly(
            "{} implements the deprecated ISlugSupport, but its slug is not a persistent property with a column of " +
                "its own. As in 0.1.8, its slugs are generated without checking that they are unique. 1.0.0 will " +
                "reject it: implement ISluggable and mark the persistent property with @Slug"
        )
    }

    @Test
    fun `generates nothing without the listener, not even in the cascade`() {
        val category = persist(Category("Tech"))
        val missing = persist(LegacyUnheard("u-1", category, "News"))
        val manual = persist(LegacyUnheard("u-2", category, "News", "tech-news"))

        update(LegacyUnheard::class.java, "u-1") { it.title = "Briefs" }
        rename(category, "Science")

        assertThat(listOf(missing, manual).map { stored(it).slug }).containsExactly(null, "tech-news")
    }

    @Test
    fun `generates nothing with a listener that has nothing to do with slugs`() {
        val entities = listOf(LegacyMisheard("m-1", "News"), LegacyMisheard("m-2", "News", "my-slug"))
        entities.forEach(::persist)

        entities.forEach { entity -> update(LegacyMisheard::class.java, entity.id) { it.title = "Briefs" } }

        assertThat(entities.map { stored(it).slug }).containsExactly(null, "my-slug")
    }

    @Test
    fun `generates nothing without an interface`() {
        val listening = listOf(LegacyUnmarked("n-1", "News"), LegacyUnmarked("n-2", "News", "my-slug"))
        val bare = listOf(LegacyBare("b-1", "News"), LegacyBare("b-2", "News", "my-slug"))
        (listening + bare).forEach(::persist)

        listening.forEach { entity -> update(LegacyUnmarked::class.java, entity.id) { it.title = "Briefs" } }
        bare.forEach { entity -> update(LegacyBare::class.java, entity.id) { it.title = "Briefs" } }

        assertThat(listening.map { stored(it).slug }).containsExactly(null, "my-slug")
        assertThat(bare.map { stored(it).slug }).containsExactly(null, "my-slug")
    }

    @Test
    fun `generates slugs that only the interface knows about, unique or not`() {
        val entities = listOf(LegacyForwarding("f-1", "Hello World"), LegacyForwarding("f-2", "Hello World"))
        entities.forEach(::persist)
        assertThat(entities.map { stored(it).permalink }).containsExactly("hello-world", "hello-world")

        entities.forEach { entity -> update(LegacyForwarding::class.java, entity.id) { it.title = "Goodbye World" } }

        assertThat(entities.map { stored(it).permalink }).containsExactly("goodbye-world", "goodbye-world")
    }

    @Test
    fun `follows the source with a slug that is not stored`() {
        persist(LegacyTransient("t-1", "Hello World"))

        inTransaction {
            val entity = entityManager.find(LegacyTransient::class.java, "t-1")
            val slugs = listOf("First", "Second").map { title ->
                entity.title = title
                entityManager.flush()
                entity.slug
            }
            assertThat(slugs).containsExactly("first", "second")

            entity.slug = "my-slug"
            entityManager.flush()
            assertThat(entity.slug).isEqualTo("my-slug")
        }
    }

    @Test
    fun `finds the slugs of entities that it does not manage`() {
        persist(LegacyBare("b-1", "News", "my-slug"))
        persist(LegacyUnheard("u-1", null, "News", "my-slug"))

        for (type in listOf(LegacyBare::class, LegacyUnheard::class)) {
            assertThat(slugs.slugExists(type, "my-slug", null)).isTrue()
            assertThat(slugs.slugExists(type, "free", null)).isFalse()
        }
        assertThat(slugs.slugExists(LegacyBare::class, "my-slug", "b-1")).isFalse()
        assertThat(slugs.slugExists(LegacyBare::class, "my-slug", null, mapOf("title" to "Briefs"))).isFalse()
    }
}
