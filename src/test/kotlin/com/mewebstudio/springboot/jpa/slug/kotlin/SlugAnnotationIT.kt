package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Inheritance
import jakarta.persistence.InheritanceType
import jakarta.persistence.ManyToOne
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.annotations.Formula
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import java.io.Serializable
import org.springframework.test.context.TestConstructor

/**
 * Field access. The database sequence issues the id after the slug has been generated, and it is never null.
 *w
 * @property title     The source of the slug.
 * @property permalink The slug.
 */
@Entity
@Table(name = "bookmarks")
@EntityListeners(SlugListener::class)
class Bookmark(
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null
) : ISluggable, Valued {
    /** Issued by a sequence. It is 0 until then, not null. */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE)
    var id: Long = 0

    /** Not part of the slug: a change of it must leave the slug alone. */
    var note: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title, note)
}

/**
 * Property access, an identifier that is not called "id", and a column that is not named after the property.
 *
 * @property code   The identifier, assigned by the application.
 * @property locale Part of the unique constraint.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "bulletins", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "url_slug"])])
@EntityListeners(SlugListener::class)
class Bulletin(
    @get:Id
    var code: String = "",
    var locale: String = "",
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug, in a column of another name. The annotation is on the getter. */
    @get:Slug
    @get:Column(name = "url_slug", nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(code, locale, title)
}

/**
 * A mapped superclass that marks the property for the slug of its entities.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@MappedSuperclass
@EntityListeners(SlugListener::class)
abstract class Linkable(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One entity type with the slug of [Linkable].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "notices")
class Notice(id: String = "", title: String = "") : Linkable(id, title)

/**
 * Another entity type with the slug of [Linkable], in a table of its own.
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "reminders")
class Reminder(id: String = "", title: String = "") : Linkable(id, title)

/**
 * Single table: the subclasses inherit the annotated property and share its constraint.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@Table(name = "events")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@EntityListeners(SlugListener::class)
abstract class Event(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One type of [Event].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
class Concert(id: String = "", title: String = "") : Event(id, title)

/**
 * Another type of [Event].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
class Fair(id: String = "", title: String = "") : Event(id, title)

/**
 * The slug of a volume is part of the slugs of its chapters, and each has another name for it.
 *
 * @property id   Assigned by the application.
 * @property name The source of the slug, and thereby of the slugs of its chapters.
 */
@Entity
@Table(name = "volumes")
@EntityListeners(SlugListener::class)
class Volume(
    @Id
    var id: String = "",
    @SlugSource
    var name: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var handle: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, name)
}

/**
 * Built from the slug of a [Volume]. Unique per locale only.
 *
 * @property code   The identifier, assigned by the application.
 * @property locale Part of the unique constraint.
 * @property volume The related entity whose slug is part of this one.
 * @property title  The second part of the slug.
 */
@Entity
@Table(name = "chapters", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "anchor"])])
@EntityListeners(SlugListener::class)
@SlugSource("volume.handle", "title")
class Chapter(
    @Id
    var code: String = "",
    var locale: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var volume: Volume? = null,
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(nullable = false)
    var anchor: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(code, locale, volume, title)
}

/**
 * A composite identifier.
 *
 * @property room   The first part.
 * @property number The second part.
 */
@Embeddable
data class ShelfMark(
    var room: String = "",
    var number: Int = 0
) : Serializable

/**
 * The composite identifier is one property.
 *
 * @property shelfMark The identifier, assigned by the application.
 * @property title     The source of the slug.
 */
@Entity
@Table(name = "volumes_on_loan")
@EntityListeners(SlugListener::class)
class Loan(
    @EmbeddedId
    var shelfMark: ShelfMark = ShelfMark(),
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(shelfMark, title)
}

/**
 * The composite identifier is spread over the properties of the entity.
 *
 * @property room   The first part of the identifier.
 * @property number The second part of the identifier.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "seats")
@IdClass(ShelfMark::class)
@EntityListeners(SlugListener::class)
class Seat(
    @Id
    var room: String = "",
    @Id
    var number: Int = 0,
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(room, number, title)
}

/**
 * A composite identifier with a part that is called "id".
 *
 * @property tenant The first part.
 * @property id     The second part. It does not identify anything on its own.
 */
data class TenantKey(
    var tenant: String = "",
    var id: Long = 0
) : Serializable

/**
 * One part of the composite identifier is called "id".
 *
 * @property tenant The first part of the identifier.
 * @property id     The second part of the identifier.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "invitations")
@IdClass(TenantKey::class)
@EntityListeners(SlugListener::class)
class Invitation(
    @Id
    var tenant: String = "",
    @Id
    var id: Long = 0,
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(tenant, id, title)
}

/**
 * Built from a value that the database computes.
 *
 * @property id     Assigned by the application.
 * @property title  The first part of the slug.
 * @property weight Decides about the [size].
 */
@Entity
@Table(name = "parcels")
@EntityListeners(SlugListener::class)
@SlugSource("title", "size")
class Parcel(
    @Id
    var id: String = "",
    var title: String = "",
    var weight: Int = 0
) : ISluggable, Valued {
    /** The second part of the slug. Hibernate reads it together with the entity. */
    @Formula("case when weight > 10 then 'large' else 'small' end")
    var size: String? = null

    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title, weight)
}

/**
 * Field access and a single identifier with another name. The property "id" is not the identifier.
 *
 * @property code  The identifier, assigned by the application.
 * @property title The source of the slug.
 * @property id    Has nothing to do with the identifier.
 */
@Entity
@Table(name = "coupons")
@EntityListeners(SlugListener::class)
class Coupon(
    @Id
    var code: String = "",
    @SlugSource
    var title: String = "",
    var id: Int = 0
) : ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(code, title, id)
}

/**
 * Shares the listener with other entities, but has nothing to do with slugs.
 *
 * @property id Assigned by the application.
 */
@Entity
@Table(name = "counters")
@EntityListeners(SlugListener::class)
class Counter(
    @Id
    var id: String = ""
) : Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id)
}

/**
 * Proves that the property for the slug and the identifier can have any name and be declared in any place. Runs in a
 * Spring Boot context against PostgreSQL, with the cascade enabled.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 * @property slugConfiguration Offers the check for existing slugs.
 */
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CascadeTestApplication::class])
class SlugAnnotationIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate,
    private val slugConfiguration: SlugAutoConfiguration
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    /**
     * Reads the slug of a bookmark from the database.
     *
     * @param bookmark Any instance of it.
     * @return The stored slug.
     */
    private fun permalinkOf(bookmark: Bookmark): String? =
        inTransaction { entityManager.find(Bookmark::class.java, bookmark.id).permalink }

    /**
     * Reads the slug of a bulletin from the database.
     *
     * @param bulletin Any instance of it.
     * @return The stored slug.
     */
    private fun permalinkOf(bulletin: Bulletin): String? =
        inTransaction { entityManager.find(Bulletin::class.java, bulletin.code).permalink }

    /**
     * Reads the slug of a chapter from the database.
     *
     * @param chapter Any instance of it.
     * @return The stored slug.
     */
    private fun anchorOf(chapter: Chapter): String? =
        inTransaction { entityManager.find(Chapter::class.java, chapter.code).anchor }

    /**
     * Saves entities.
     *
     * @param oneTransaction Whether all of them are saved in the same transaction, or each in its own.
     * @param entities       The entities.
     */
    private fun saveAll(oneTransaction: Boolean, vararg entities: Valued) {
        if (oneTransaction) inTransaction { entities.forEach(entityManager::persist) } else entities.forEach(::persist)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `generates unique slugs`(oneTransaction: Boolean) {
        val bookmarks = List(3) { Bookmark("Hello World") }

        saveAll(oneTransaction, *bookmarks.toTypedArray())

        assertThat(bookmarks.map(::permalinkOf)).containsExactly("hello-world", "hello-world-2", "hello-world-3")
    }

    @Test
    fun `follows the source and keeps manual slugs`() {
        val generated = persist(Bookmark("Hello World"))
        val manual = persist(Bookmark("Hello World", permalink = "my-slug"))

        listOf(generated, manual).forEach { bookmark ->
            update(Bookmark::class.java, bookmark.id) { it.note = "changed" }
        }
        assertThat(listOf(generated, manual).map(::permalinkOf)).containsExactly("hello-world", "my-slug")

        listOf(generated, manual).forEach { bookmark ->
            update(Bookmark::class.java, bookmark.id) { it.title = "Goodbye World" }
        }
        assertThat(listOf(generated, manual).map(::permalinkOf)).containsExactly("goodbye-world", "my-slug")

        update(Bookmark::class.java, manual.id) { it.permalink = null }
        assertThat(permalinkOf(manual)).isEqualTo("goodbye-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `supports property access and a composite constraint on another column name`(oneTransaction: Boolean) {
        val bulletins = listOf(
            Bulletin("b-1", "en", "Hello World"),
            Bulletin("b-2", "tr", "Hello World"),
            Bulletin("b-3", "en", "Hello World")
        )

        saveAll(oneTransaction, *bulletins.toTypedArray())

        assertThat(bulletins.map(::permalinkOf)).containsExactly("hello-world", "hello-world", "hello-world-2")

        update(Bulletin::class.java, "b-3") { it.title = "Hello, World!" }
        assertThat(permalinkOf(bulletins[2])).isEqualTo("hello-world-2")
        update(Bulletin::class.java, "b-3") { it.title = "Goodbye World" }
        assertThat(permalinkOf(bulletins[2])).isEqualTo("goodbye-world")
    }

    @Test
    fun `slugExists looks into the annotated property`() {
        val bulletin = persist(Bulletin("b-1", "en", "Hello World"))

        assertThat(slugConfiguration.slugExists(Bulletin::class, "hello-world", null)).isTrue()
        assertThat(slugConfiguration.slugExists(Bulletin::class, "hello-world", bulletin.code)).isFalse()
        assertThat(slugConfiguration.slugExists(Bulletin::class, "hello-world", null, mapOf("locale" to "tr")))
            .isFalse()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `finds the annotation in a mapped superclass`(oneTransaction: Boolean) {
        val links = listOf(Notice("n-1", "Hello World"), Reminder("r-1", "Hello World"), Reminder("r-2", "Hello World"))

        saveAll(oneTransaction, *links.toTypedArray())

        assertThat(links.map { stored -> inTransaction { entityManager.find(stored.javaClass, stored.id).permalink } })
            .containsExactly("hello-world", "hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `finds the annotation in a parent entity`(oneTransaction: Boolean) {
        val events = listOf(Concert("e-1", "Hello World"), Fair("e-2", "Hello World"))

        saveAll(oneTransaction, *events.toTypedArray())

        assertThat(events.map { stored -> inTransaction { entityManager.find(stored.javaClass, stored.id).permalink } })
            .containsExactly("hello-world", "hello-world-2")
    }

    @Test
    fun `cascades between entities whose slug properties have different names`() {
        val volume = persist(Volume("v-1", "Tech"))
        val generated = listOf("en", "tr", "en").mapIndexed { index, locale ->
            persist(Chapter("c-$index", locale, volume, "News"))
        }
        val manual = persist(Chapter("c-9", "en", volume, "News").apply { anchor = "my-slug" })
        assertThat(generated.map(::anchorOf)).containsExactly("tech-news", "tech-news", "tech-news-2")

        inTransaction {
            val managed = entityManager.find(Chapter::class.java, "c-1")
            entityManager.find(Volume::class.java, volume.id).name = "Science"
            entityManager.flush()
            assertThat(managed.anchor).isEqualTo("science-news")
        }

        assertThat(generated.map(::anchorOf))
            .containsExactlyInAnyOrder("science-news", "science-news", "science-news-2")
        assertThat(anchorOf(manual)).isEqualTo("my-slug")
        assertThat(stored(volume).handle).isEqualTo("science")
    }

    @Test
    fun `supports composite identifiers`() {
        val marks = listOf(ShelfMark("A", 1), ShelfMark("A", 2))
        marks.forEach { persist(Loan(it, "Hello World")) }
        marks.forEach { (room, number) -> persist(Seat(room, number, "Hello World")) }

        marks.forEach { mark -> update(Loan::class.java, mark) { it.title = "Hello, World!" } }
        marks.forEach { mark -> update(Seat::class.java, mark) { it.title = "Hello, World!" } }

        val slugs = inTransaction {
            marks.map { entityManager.find(Loan::class.java, it).permalink } +
                marks.map { entityManager.find(Seat::class.java, it).permalink }
        }
        assertThat(slugs).containsExactly("hello-world", "hello-world-2", "hello-world", "hello-world-2")
    }

    @Test
    fun `supports a composite identifier with a part called id`() {
        val keys = listOf(TenantKey("a", 1), TenantKey("b", 1))
        keys.forEach { (tenant, id) -> persist(Invitation(tenant, id, "Hello World")) }

        update(Invitation::class.java, keys[0]) { it.title = "Goodbye World" }
        update(Invitation::class.java, keys[1]) { it.title = "Goodbye World" }

        assertThat(inTransaction { keys.map { entityManager.find(Invitation::class.java, it).permalink } })
            .containsExactly("goodbye-world", "goodbye-world-2")
        assertThat(keys.map { slugConfiguration.slugExists(Invitation::class, "goodbye-world", it) })
            .containsExactly(false, true)
    }

    @Test
    fun `builds a slug from a value that the database computes`() {
        val parcel = persist(Parcel("p-1", "Books", 20))
        assertThat(stored(parcel).permalink).describedAs("nothing is computed before the insert").isEqualTo("books")

        update(Parcel::class.java, parcel.id) { it.permalink = null }
        assertThat(stored(parcel).permalink).isEqualTo("books-large")

        update(Parcel::class.java, parcel.id) { it.title = "Tools" }
        assertThat(stored(parcel).permalink).isEqualTo("tools-large")
    }

    @Test
    fun `a custom provider receives the entity itself`() {
        val bulletin = persist(Bulletin("b-1", "en", "Hello World"))
        val provider = SlugRegistry.getSluggableProvider()
        val seen = mutableListOf<Any?>()
        SlugRegistry.setSluggableProvider(object : ISluggableProvider {
            override fun generateSlug(
                entity: ISluggable,
                slug: String,
                compositeConstraintFields: Map<String, Any?>
            ): String {
                seen.addAll(listOf(entity, slug, compositeConstraintFields))
                return "custom-" + provider.generateSlug(entity, slug, compositeConstraintFields)
            }
        })
        val managed = try {
            inTransaction {
                entityManager.find(Bulletin::class.java, bulletin.code).also { it.title = "Goodbye World" }
            }
        } finally {
            SlugRegistry.setSluggableProvider(provider)
        }

        assertThat(seen).containsExactly(managed, "goodbye-world", mapOf("locale" to "en"))
        assertThat(permalinkOf(bulletin)).isEqualTo("custom-goodbye-world")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `supports a single identifier with any name`(oneTransaction: Boolean) {
        val coupons = listOf(Coupon("SPRING", "Hello World"), Coupon("SUMMER", "Hello World"))
        val provider = SlugRegistry.getSluggableProvider()
        val seen = mutableListOf<String>()
        SlugRegistry.setSluggableProvider(object : ISluggableProvider {
            override fun generateSlug(
                entity: ISluggable,
                slug: String,
                compositeConstraintFields: Map<String, Any?>
            ): String {
                seen += (entity as Coupon).code
                return provider.generateSlug(entity, slug, compositeConstraintFields)
            }
        })
        try {
            saveAll(oneTransaction, *coupons.toTypedArray())
            assertThat(coupons.map { stored(it).permalink }).containsExactly("hello-world", "hello-world-2")

            // Its own slug is free for an entity: that takes the identifier
            update(Coupon::class.java, "SUMMER") { it.title = "Hello, World!" }
            assertThat(coupons.map { stored(it).permalink }).containsExactly("hello-world", "hello-world-2")

            update(Coupon::class.java, "SPRING") { it.title = "Goodbye World" }
            assertThat(coupons.map { stored(it).permalink }).containsExactly("goodbye-world", "hello-world-2")
        } finally {
            SlugRegistry.setSluggableProvider(provider)
        }

        assertThat(seen).containsExactly("SPRING", "SUMMER", "SPRING")
        assertThat(slugConfiguration.slugExists(Coupon::class, "goodbye-world", "SPRING")).isFalse()
        assertThat(slugConfiguration.slugExists(Coupon::class, "goodbye-world", "SUMMER")).isTrue()
    }

    @Test
    fun `ignores an entity that has nothing to do with slugs`() {
        persist(Counter("c-1"))

        assertThat(inTransaction { entityManager.find(Counter::class.java, "c-1") }).isNotNull()
    }
}
