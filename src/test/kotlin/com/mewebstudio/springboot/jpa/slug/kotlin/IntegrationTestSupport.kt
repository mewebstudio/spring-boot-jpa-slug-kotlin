package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.Inheritance
import jakarta.persistence.InheritanceType
import jakarta.persistence.ManyToOne
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.PrePersist
import jakarta.persistence.Table
import jakarta.persistence.Transient
import jakarta.persistence.UniqueConstraint
import jakarta.persistence.Version
import java.math.BigDecimal
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.annotations.Generated
import org.junit.jupiter.api.BeforeEach
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.SharedEntityManagerCreator
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.sql.SQLException
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * One PostgreSQL server for the whole test JVM. This is the only place where a test gets a database from.
 *
 * Failsafe gives every integration test class a JVM of its own, so a class never meets the server or a cached
 * application context of another one, and their order does not matter. The server starts when the first application of
 * the JVM asks for the [properties], that is, before its context. No test stops it: Testcontainers removes it when the
 * JVM exits.
 */
object Postgres {
    /** The server. */
    private val container = startServer()

    /** Connects a Spring application to the server. The schema is created anew for every application. */
    val properties: Map<String, String> = mapOf(
        "spring.datasource.url" to container.jdbcUrl,
        "spring.datasource.username" to container.username,
        "spring.datasource.password" to container.password,
        "spring.jpa.hibernate.ddl-auto" to "create",
        "spring.jpa.open-in-view" to "false"
    )

    /**
     * Starts the server and connects to it once, in the way the applications do.
     *
     * Testcontainers reads in the log of the server that it is ready. That does not show whether Docker forwards the
     * port. If it does not, the applications fail with an error about the dialect of Hibernate, which hides the cause.
     *
     * @return The running server. The version is one that is supported for years.
     * @throws IllegalStateException if the server cannot be reached from here.
     */
    private fun startServer(): PostgreSQLContainer {
        val server = PostgreSQLContainer("postgres:17-alpine")
        server.start()
        try {
            DriverManager.getConnection(server.jdbcUrl, server.username, server.password).close()
        } catch (e: SQLException) {
            throw IllegalStateException(
                "PostgreSQL is ready in container ${server.containerId}, but cannot be reached at ${server.jdbcUrl}. " +
                    "Check the port forwarding of Docker, and run the tests again",
                e
            )
        }
        return server
    }
}

/** Declares a bean method on purpose: Spring then subclasses the class that carries [EnableSlug]. */
@Configuration
@EnableAutoConfiguration
@EnableSlug
class SlugTestApplication {
    /**
     * Gives the tests a way around Hibernate.
     *
     * @param dataSource The data source of the application.
     * @return The template.
     */
    @Bean
    fun testJdbc(dataSource: DataSource) = JdbcTemplate(dataSource)
}

/** Has two transaction managers and no primary one: the cascade must not depend on picking one. */
@Configuration
@EnableAutoConfiguration
@EnableSlug(cascade = true)
class CascadeTestApplication {
    /**
     * The transaction manager that the tests use.
     *
     * @param factory The entity manager factory of the application.
     * @return The transaction manager.
     */
    @Bean
    fun transactionManager(factory: EntityManagerFactory): PlatformTransactionManager = JpaTransactionManager(factory)

    /**
     * The one that makes the choice ambiguous.
     *
     * @param dataSource The data source of the application.
     * @return The transaction manager.
     */
    @Bean
    fun otherTransactionManager(dataSource: DataSource): PlatformTransactionManager =
        DataSourceTransactionManager(dataSource)
}

/** Transliterates Turkish letters. The prefix would show up twice if the library applied the generator twice. */
class PrefixSlugGenerator : ISlugGenerator {
    /**
     * Builds the slug.
     *
     * @param input The source of the slug.
     * @return The slug with its prefix.
     */
    override fun generate(input: String?): String? = input
        ?.replace('ı', 'i')
        ?.let { Normalizer.normalize(it, Normalizer.Form.NFD) }
        ?.replace(Regex("\\p{M}+"), "")
        ?.lowercase(Locale.ROOT)
        ?.replace(Regex("[^a-z0-9]+"), "-")
        ?.trim('-')
        ?.let { "post-$it" }
}

/** Uses a generator of the application, and the cascade. */
@Configuration
@EnableAutoConfiguration
@EnableSlug(generator = PrefixSlugGenerator::class, cascade = true)
class CustomGeneratorTestApplication

/**
 * Knows which values the application has given it. The library writes nothing but slugs, so these values have to be the
 * same after an entity has been saved, see [SlugIntegrationTest.persist].
 */
interface Valued {
    /**
     * Lists the values.
     *
     * @return Everything that is neither a slug nor written by the database, by Hibernate or by a callback.
     */
    fun values(): List<Any?>
}

/** Lets the tests read the slug of any entity. The library knows nothing of it: it looks for [Slug]. */
interface Slugged : ISluggable, Valued {
    /** The slug. The entities mark their implementation with [Slug]. */
    var slug: String?
}

/** Gets its identifier from the database: there is none until the row has been inserted. */
@MappedSuperclass
abstract class EntityWithUuid {
    /** Issued by the database. */
    @Id
    @Generated
    @Column(columnDefinition = "uuid default gen_random_uuid()")
    var id: UUID? = null
}

/** Leaves the mapping of the slug to the entity. */
@MappedSuperclass
abstract class EntityWithSlug : EntityWithUuid(), Slugged

/** The usual case: the slug is unique on its own. */
@MappedSuperclass
abstract class EntityWithUniqueSlug : EntityWithSlug() {
    /** The slug. Unique, and not empty in the database. */
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
}

/**
 * A slug built from one property, and unique on its own.
 *
 * @property title The source of the slug.
 * @property slug  The slug. Unique, and not empty in the database.
 */
@Entity
@Table(name = "posts")
@EntityListeners(SlugListener::class)
class Post(
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : EntityWithSlug() {
    /** Not part of the slug: a change of it must leave the slug alone. */
    var note: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title, note)
}

/**
 * Like [Post], but the application assigns the identifier: inserts wait for the end of the transaction.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug. Unique, and not empty in the database.
 */
@Entity
@Table(name = "assigned_posts")
@EntityListeners(SlugListener::class)
class AssignedPost(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Like [AssignedPost], but it does something else when it is saved, such as writing a protocol.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@Entity
@Table(name = "notifying_posts")
@EntityListeners(SlugListener::class)
class NotifyingPost(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = ""
) : Slugged {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null

    /** What to do when the slug has been generated, but Hibernate has not accepted the entity yet. */
    @Transient
    var beforeInsert: () -> Unit = {}

    /** Calls [beforeInsert]. */
    @PrePersist
    fun notifyOthers() = beforeInsert()

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/** An enum as part of a slug. */
enum class EditionFormat { EBOOK }

/**
 * Built from a text, a number and an enum, some of which can be missing.
 *
 * @property title  The first part of the slug.
 * @property number The second part of the slug.
 * @property format The third part of the slug.
 */
@Entity
@Table(name = "editions")
@EntityListeners(SlugListener::class)
@SlugSource("title", "number", "format")
class Edition(
    var title: String = "",
    var number: Long? = null,
    @Enumerated(EnumType.STRING)
    var format: EditionFormat? = null
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title, number, format)
}

/**
 * The reference is issued by the database, so it is unknown until the row has been inserted.
 *
 * @property title The first part of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "listings")
@EntityListeners(SlugListener::class)
@SlugSource("title", "referenceNumber")
class Listing(
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : EntityWithSlug() {
    /** The second part of the slug, issued by the database. */
    @Generated
    @Column(name = "reference_number", columnDefinition = "bigserial", updatable = false)
    var referenceNumber: Long? = null

    /** Not part of the slug: a change of it must leave the slug alone. */
    var note: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title, note)
}

/**
 * Numeric field-level source.
 *
 * @property number The source of the slug. It has to be converted to text.
 */
@Entity
@Table(name = "tickets")
@EntityListeners(SlugListener::class)
class Ticket(
    @SlugSource
    var number: Long = 0
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(number)
}

/**
 * The slug is unique per locale only.
 *
 * @property locale Part of the unique constraint.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "translations", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "slug"])])
@EntityListeners(SlugListener::class)
class Translation(
    var locale: String = "",
    @SlugSource
    var title: String = ""
) : EntityWithSlug() {
    /** The slug. */
    @Slug
    @Column(nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(locale, title)
}

/**
 * Has no slug itself. The slugs of other entities are built from its name.
 *
 * @property name Part of the slugs of dependent entities.
 */
@Entity
@Table(name = "categories")
class Category(var name: String = "") : EntityWithUuid(), Valued {
    /** Not part of any slug. */
    var description: String? = null

    /** Computed and not mapped, so Hibernate knows nothing about it. */
    @get:Transient
    val label: String
        get() = "$name label"

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(name, description)
}

/**
 * Built from a related entity and an own property.
 *
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity
@Table(name = "articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class Article(
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** Not part of the slug: a change of it must leave the slug alone. */
    var note: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(category, title, note)
}

/**
 * Depends on a related entity and is unique per locale only.
 *
 * @property locale   Part of the unique constraint.
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity
@Table(name = "article_translations", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "slug"])])
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class ArticleTranslation(
    var locale: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithSlug() {
    /** The slug. */
    @Slug
    @Column(nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(locale, category, title)
}

/**
 * The column of the slug has another name than its property.
 *
 * @property locale   Part of the unique constraint.
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity
@Table(name = "guides", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "url_slug"])])
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class Guide(
    var locale: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithSlug() {
    /** The slug, in a column of another name. */
    @Slug
    @Column(name = "url_slug", nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(locale, category, title)
}

/**
 * Two independent unique constraints that include the slug. The application assigns the id.
 *
 * @property id     Assigned by the application.
 * @property locale Part of one unique constraint.
 * @property tenant Part of the other unique constraint.
 * @property title  The source of the slug.
 */
@Entity
@Table(
    name = "pages",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["locale", "slug"]),
        UniqueConstraint(columnNames = ["tenant", "slug"])
    ]
)
@EntityListeners(SlugListener::class)
class Page(
    @Id
    var id: String = "",
    var locale: String? = null,
    var tenant: String? = null,
    @SlugSource
    var title: String = ""
) : Slugged {
    /** The slug. */
    @Slug
    @Column(nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, locale, tenant, title)
}

/** Holds an entity class, whose name in queries is therefore not its simple name. */
object Newsroom {
    /**
     * Like [Article], but nested.
     *
     * @property category The related entity that the slug is built from.
     * @property title    The source of the slug.
     */
    @Entity
    @Table(name = "dispatches")
    @EntityListeners(SlugListener::class)
    @SlugSource("category.name", "title")
    class Dispatch(
        @ManyToOne(fetch = FetchType.LAZY)
        var category: Category? = null,
        var title: String = ""
    ) : EntityWithUniqueSlug() {
        /** @return What the application has set, apart from the slug. */
        override fun values() = listOf(category, title)
    }
}

/**
 * Like [Article], but with another name in queries.
 *
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity(name = "Memorandum")
@Table(name = "circulars")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class Circular(
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(category, title)
}

/**
 * Like [Article], with optimistic locking.
 *
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity
@Table(name = "versioned_articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class VersionedArticle(
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** Not part of the slug: a change of it must leave the slug alone. */
    var note: String? = null

    /** Incremented by every update, whoever makes it. */
    @Version
    var version: Long = 0

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(category, title, note)
}

/**
 * Built from a computed property of the related entity.
 *
 * @property category The related entity that the slug is built from.
 * @property title    The source of the slug.
 */
@Entity
@Table(name = "labelled_articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.label", "title")
class LabelledArticle(
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(category, title)
}

/**
 * Built from two related entities of the same type.
 *
 * @property first  The first part of the slug.
 * @property second The second part of the slug, of the same type.
 */
@Entity
@Table(name = "comparisons")
@EntityListeners(SlugListener::class)
@SlugSource("first.name", "second.name")
class Comparison(
    @ManyToOne(fetch = FetchType.LAZY)
    var first: Category? = null,
    @ManyToOne(fetch = FetchType.LAZY)
    var second: Category? = null
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(first, second)
}

/**
 * Single table: the unique constraint covers all subclasses.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "publications")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@EntityListeners(SlugListener::class)
abstract class Publication(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One type of [Publication].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
class Book(id: String = "", title: String = "") : Publication(id, title)

/**
 * Another type of [Publication].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
class Magazine(id: String = "", title: String = "") : Publication(id, title)

/**
 * Single table whose root knows nothing about slugs. The subclasses share the columns, not the properties.
 *
 * @property id Assigned by the application.
 */
@Entity
@Table(name = "media", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "slug"])])
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
abstract class Medium(
    @Id
    var id: String = ""
)

/**
 * Maps the slug and its constraint column itself.
 *
 * @property locale Part of the unique constraint.
 * @property title  The source of the slug.
 * @param id        Assigned by the application.
 */
@Entity
@EntityListeners(SlugListener::class)
class Photo(
    id: String = "",
    @Column(name = "locale")
    var locale: String = "",
    @SlugSource
    @Column(name = "title")
    var title: String = ""
) : Medium(id), Slugged {
    /** The slug, in a column that is shared with [Video]. */
    @Slug
    @Column(name = "slug")
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, locale, title)
}

/**
 * Maps the same columns as [Photo] through properties of its own.
 *
 * @property language Part of the unique constraint. [Photo] calls it differently.
 * @property title    The source of the slug.
 * @param id          Assigned by the application.
 */
@Entity
@EntityListeners(SlugListener::class)
class Video(
    id: String = "",
    @Column(name = "locale")
    var language: String = "",
    @SlugSource
    @Column(name = "title")
    var title: String = ""
) : Medium(id), Slugged {
    /** The slug, in a column that is shared with [Photo]. */
    @Slug
    @Column(name = "slug")
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, language, title)
}

/**
 * Joined tables: the slug and its constraint are in the table of the root.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "vehicles")
@Inheritance(strategy = InheritanceType.JOINED)
@EntityListeners(SlugListener::class)
abstract class Vehicle(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One type of [Vehicle].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "cars")
class Car(id: String = "", title: String = "") : Vehicle(id, title)

/**
 * Another type of [Vehicle].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "trucks")
class Truck(id: String = "", title: String = "") : Vehicle(id, title)

/**
 * Table per class: the subclasses inherit the mapping, but each has a table and a constraint of its own.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "documents")
@Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
@EntityListeners(SlugListener::class)
abstract class Document(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One type of [Document].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "invoices")
class Invoice(id: String = "", title: String = "") : Document(id, title)

/**
 * Another type of [Document].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "letters")
class Letter(id: String = "", title: String = "") : Document(id, title)

/**
 * Table per class, and the parent can be saved as well.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "contracts")
@Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
@EntityListeners(SlugListener::class)
class Contract(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * A [Contract] with a table and a constraint of its own.
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "leases")
class Lease(id: String = "", title: String = "") : Contract(id, title)

/**
 * The slug is unique per amount only.
 *
 * @property id     Assigned by the application.
 * @property amount Part of the unique constraint. The database does not care how many zeros are at its end.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "tariffs", uniqueConstraints = [UniqueConstraint(columnNames = ["amount", "slug"])])
@EntityListeners(SlugListener::class)
class Tariff(
    @Id
    var id: String = "",
    var amount: BigDecimal? = null,
    @SlugSource
    var title: String = ""
) : Slugged {
    /** The slug. */
    @Slug
    @Column(nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, amount, title)
}

/**
 * Each entity has a table and a constraint of its own.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 * @property slug  The slug.
 */
@MappedSuperclass
@EntityListeners(SlugListener::class)
abstract class Exhibit(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : Slugged {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * One type of [Exhibit].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "paintings")
class Painting(id: String = "", title: String = "") : Exhibit(id, title)

/**
 * Another type of [Exhibit].
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "sculptures")
class Sculpture(id: String = "", title: String = "") : Exhibit(id, title)

/**
 * Property access: the mapping is on the getters. The slug is unique on its own and per locale.
 *
 * @property id     Assigned by the application. The annotation on its getter selects property access.
 * @property locale Part of the unique constraint.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "leaflets", uniqueConstraints = [UniqueConstraint(columnNames = ["locale", "slug"])])
@EntityListeners(SlugListener::class)
class Leaflet(
    @get:Id
    var id: String = "",
    var locale: String = "",
    @SlugSource
    var title: String = ""
) : Slugged {
    /** The slug. Only the annotation on the getter says that it is unique. */
    @get:Slug
    @get:Column(unique = true, nullable = false)
    override var slug: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, locale, title)
}

/**
 * Field access without a getter for the name.
 *
 * @property name The source of the slug.
 */
@Entity
@Table(name = "authors")
class Author(private var name: String = "") : EntityWithUuid(), Valued {
    /**
     * Changes the name, which cannot be set from outside.
     *
     * @param name The new name.
     */
    fun rename(name: String) {
        this.name = name
    }

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(name)
}

/**
 * A subclass of an entity that slugs are built from.
 *
 * @param name Part of the slugs of dependent entities.
 */
@Entity
class GuestAuthor(name: String = "") : Author(name)

/**
 * Built from a property of the related entity that has no getter.
 *
 * @property author The related entity that the slug is built from.
 * @property title  The source of the slug.
 */
@Entity
@Table(name = "essays")
@EntityListeners(SlugListener::class)
@SlugSource("author.name", "title")
class Essay(
    @ManyToOne(fetch = FetchType.LAZY)
    var author: Author? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(author, title)
}

/**
 * Has a slug itself, and other slugs are built from it.
 *
 * @property title The source of the slug, and thereby of the slugs that depend on it.
 */
@Entity
@Table(name = "sections")
@EntityListeners(SlugListener::class)
class Section(
    @SlugSource
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(title)
}

/**
 * Built from the slug of the related entity.
 *
 * @property section The related entity whose slug is part of this one.
 * @property title   The source of the slug.
 */
@Entity
@Table(name = "stories")
@EntityListeners(SlugListener::class)
@SlugSource("section.slug", "title")
class Story(
    @ManyToOne(fetch = FetchType.LAZY)
    var section: Section? = null,
    var title: String = ""
) : EntityWithUniqueSlug() {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(section, title)
}

/**
 * What the integration tests share: a clean database, transactions and access to stored slugs.
 *
 * Each subclass says itself that Spring provides its constructor parameters, because tools look for that on the class
 * that runs.
 *
 * @property entityManagerFactory The factory of the application under test.
 * @property jdbc                 Reads and changes rows without Hibernate.
 */
abstract class SlugIntegrationTest(
    protected val entityManagerFactory: EntityManagerFactory,
    protected val jdbc: JdbcTemplate
) {
    /** Takes part in the current transaction. */
    protected val entityManager: EntityManager =
        SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory)

    /** Runs code in a transaction, committed at the end unless the code says otherwise. */
    protected val transaction = TransactionTemplate(JpaTransactionManager(entityManagerFactory))

    /** Empties all tables, so that slugs of other tests are not in the way. */
    @BeforeEach
    fun emptyTables() {
        jdbc.execute(TRUNCATE_TABLES)
    }

    /**
     * Runs code in a transaction and commits it.
     *
     * @param block The code.
     * @return Its result.
     */
    protected fun <T> inTransaction(block: () -> T): T {
        var result: Result<T>? = null
        transaction.executeWithoutResult { result = Result.success(block()) }
        return result!!.getOrThrow()
    }

    /**
     * Saves a new entity in a transaction of its own, and expects that this changes nothing but its slug.
     *
     * @param entity The entity.
     * @return The same entity, detached.
     */
    protected fun <T : Valued> persist(entity: T): T {
        val values = entity.values()
        inTransaction { entityManager.persist(entity) }
        assertThat(entity.values()).describedAs("values of ${entity.javaClass.simpleName}").isEqualTo(values)
        return entity
    }

    /**
     * Changes a stored entity in a transaction of its own.
     *
     * @param type   The entity class.
     * @param id     The identifier.
     * @param change Receives the managed entity.
     */
    protected fun <T : Any> update(type: Class<T>, id: Any?, change: (T) -> Unit) =
        inTransaction { change(entityManager.find(type, id)) }

    /**
     * Changes the name of a stored category, on which other slugs depend.
     *
     * @param category The category.
     * @param name     The new name.
     */
    protected fun rename(category: Category, name: String) =
        update(Category::class.java, category.id) { it.name = name }

    /**
     * Reads an entity from the database.
     *
     * @param entity Any instance of it.
     * @return A new instance with the stored values.
     */
    protected fun <T : Any> stored(entity: T): T = inTransaction {
        entityManager.find(entity.javaClass, entityManagerFactory.persistenceUnitUtil.getIdentifier(entity))
    }

    /**
     * Reads the slug of an entity from the database.
     *
     * @param entity Any instance of it.
     * @return The stored slug.
     */
    protected fun storedSlug(entity: Slugged): String? = stored(entity).slug

    /**
     * Runs code on another thread, and therefore outside the current transaction.
     *
     * @param block The code.
     * @return Its result.
     */
    protected fun <T> elsewhere(block: () -> T): T = CompletableFuture.supplyAsync(block).get(30, TimeUnit.SECONDS)

    /**
     * Hides the table of the articles from the library while some code runs, so that its queries fail.
     *
     * @param block The code.
     */
    protected fun withoutArticles(block: () -> Unit) {
        jdbc.execute("alter table articles rename to hidden_table")
        try {
            block()
        } finally {
            jdbc.execute("alter table hidden_table rename to articles")
        }
    }

    /** Connects every application under test to the database. */
    companion object {
        /** Empties the tables that Hibernate has created, all at once because they refer to each other. */
        private const val TRUNCATE_TABLES = """
            do 'begin
                execute (
                    select ''truncate '' || string_agg(format(''%I'', tablename), '', '')
                    from pg_tables where schemaname = ''public''
                );
            end'
        """

        /**
         * Adds the properties of the server to the environment of the application. Spring calls it.
         *
         * @param registry Receives the properties.
         */
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) =
            Postgres.properties.forEach { (name, value) -> registry.add(name) { value } }
    }
}
