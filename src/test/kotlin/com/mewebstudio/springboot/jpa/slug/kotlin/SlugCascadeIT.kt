package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.ManyToOne
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.io.Serializable
import java.net.InetAddress
import java.util.Objects
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.ConcurrencyFailureException
import org.springframework.jdbc.core.JdbcTemplate
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.springframework.test.context.TestConstructor

/** What the entities have in common that differ in their identifiers. */
@MappedSuperclass
abstract class LinkedArticle : ISluggable {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null
}

/**
 * Built from a related entity. The composite identifier is one property.
 *
 * @property shelfMark The identifier, assigned by the application.
 * @property category  The related entity that the slug is built from.
 * @property title     The second part of the slug.
 */
@Entity
@Table(name = "loaned_articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class LoanedArticle(
    @EmbeddedId
    var shelfMark: ShelfMark = ShelfMark(),
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : LinkedArticle(), Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(shelfMark, category, title)
}

/**
 * Built from a related entity. The composite identifier is spread over the properties of the entity.
 *
 * @property room     The first part of the identifier.
 * @property number   The second part of the identifier.
 * @property category The related entity that the slug is built from.
 * @property title    The second part of the slug.
 */
@Entity
@Table(name = "shelved_articles")
@IdClass(ShelfMark::class)
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class ShelvedArticle(
    @Id
    var room: String = "",
    @Id
    var number: Int = 0,
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : LinkedArticle(), Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(room, number, category, title)
}

/**
 * Built from a related entity that Hibernate loads together with it. One part of the composite identifier is called
 * "id".
 *
 * @property tenant   The first part of the identifier.
 * @property id       The second part of the identifier.
 * @property category The related entity that the slug is built from.
 * @property title    The second part of the slug.
 */
@Entity
@Table(name = "tenant_articles")
@IdClass(TenantKey::class)
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class TenantArticle(
    @Id
    var tenant: String = "",
    @Id
    var id: Long = 0,
    @ManyToOne
    var category: Category? = null,
    var title: String = ""
) : LinkedArticle(), Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(tenant, id, category, title)
}

/**
 * A composite identifier that cannot be told from another one by its text, and that is not comparable.
 *
 * @property number    The first part.
 * @property signature The second part.
 * @property terminal  The third part. Hibernate has no order for addresses.
 */
@Embeddable
class SignatureKey(
    var number: Int = 0,
    var signature: ByteArray = byteArrayOf(),
    var terminal: InetAddress = InetAddress.getLoopbackAddress()
) : Serializable {
    /**
     * Compares the parts.
     *
     * @param other Any object.
     * @return True if all of them are the same.
     */
    override fun equals(other: Any?): Boolean = other is SignatureKey && number == other.number &&
        signature.contentEquals(other.signature) && terminal == other.terminal

    /** @return A number that is the same for equal keys. */
    override fun hashCode(): Int = Objects.hash(number, signature.contentHashCode(), terminal)

    /** @return The same text for all keys. */
    override fun toString(): String = "SignatureKey"
}

/**
 * Built from a related entity, with a [SignatureKey].
 *
 * @property key      The identifier, assigned by the application.
 * @property category The related entity that the slug is built from.
 * @property title    The second part of the slug.
 */
@Entity
@Table(name = "signed_articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class SignedArticle(
    @EmbeddedId
    var key: SignatureKey = SignatureKey(),
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : LinkedArticle(), Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(key, category, title)
}

/**
 * Leaves the types of the identifier and of the version to its entities.
 *
 * @param K      The type of the identifier.
 * @param V      The type of the version.
 * @property key The identifier, assigned by the application.
 */
@MappedSuperclass
abstract class Keyed<K : Any, V : Any>(
    @Id
    @Column(name = "article_key")
    var key: K? = null
) : LinkedArticle() {
    /** Incremented by every update. */
    @Version
    var version: V? = null
}

/**
 * Built from a related entity. The inherited identifier and version have type parameters.
 *
 * @param key         The identifier, assigned by the application.
 * @property category The related entity that the slug is built from.
 * @property title    The second part of the slug.
 */
@Entity
@Table(name = "keyed_articles")
@EntityListeners(SlugListener::class)
@SlugSource("category.name", "title")
class KeyedArticle(
    key: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : Keyed<String, Int>(key), Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(key, category, title)
}

/**
 * Proves that slugs follow the entities that they are built from, in the presence of manual slugs and of other
 * transactions. The connection pool is smaller than the number of concurrent transactions, so a refresh that needs a
 * second connection would fail.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(
    classes = [CascadeTestApplication::class],
    properties = ["spring.datasource.hikari.maximum-pool-size=2", "spring.datasource.hikari.connection-timeout=5000"]
)
class SlugCascadeIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    /**
     * Does something once, after the library has read the dependents, and before it locks any of them.
     *
     * @param action What to do at that point.
     * @param block  The code that causes the refresh.
     */
    private fun whileReading(action: () -> Unit, block: () -> Unit) {
        val pending = AtomicBoolean(true)
        val generator = SlugUtil.getGenerator()
        SlugUtil.setGenerator(object : ISlugGenerator {
            override fun generate(input: String?): String? {
                if (pending.getAndSet(false)) action()
                return generator.generate(input)
            }
        })
        try {
            block()
        } finally {
            SlugUtil.setGenerator(generator)
        }
    }

    /**
     * Runs several blocks at the same time.
     *
     * @param blocks The blocks. Each gets a thread, and they start together.
     * @return How each of them ended.
     */
    private fun concurrently(blocks: List<() -> Unit>): List<Result<Unit>> {
        val start = CyclicBarrier(blocks.size)
        val executor = Executors.newFixedThreadPool(blocks.size)
        try {
            return blocks.map { block ->
                executor.submit(Callable {
                    start.await(10, TimeUnit.SECONDS)
                    runCatching(block)
                })
            }.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    /**
     * Does something whenever the library is about to compute the new slug of a dependent. The rows are locked then.
     *
     * @param action What to do at that point.
     * @param block  The code that causes the refresh.
     */
    private fun whileGenerating(action: () -> Unit, block: () -> Unit) {
        val provider = SlugRegistry.getSluggableProvider()
        SlugRegistry.setSluggableProvider(object : ISluggableProvider {
            override fun generateSlug(
                entity: ISluggable,
                slug: String,
                compositeConstraintFields: Map<String, Any?>
            ): String {
                action()
                return provider.generateSlug(entity, slug, compositeConstraintFields)
            }
        })
        try {
            block()
        } finally {
            SlugRegistry.setSluggableProvider(provider)
        }
    }

    /**
     * Runs code while articles can be stored without a slug.
     *
     * @param block The code.
     */
    private fun allowingMissingSlugs(block: () -> Unit) {
        jdbc.execute(ALLOW_MISSING_SLUGS)
        try {
            block()
        } finally {
            // A slug that is still missing would keep the constraints from coming back
            emptyTables()
            jdbc.execute(REQUIRE_SLUGS)
        }
    }

    @Test
    fun `refreshes dependents with several transaction managers in the context`() {
        val category = persist(Category("Tech"))
        val news = persist(Article(category, "News"))
        val duplicate = persist(Article(category, "News"))
        val unrelated = persist(Article(persist(Category("Food")), "News"))
        assertThat(storedSlug(news)).isEqualTo("tech-news")

        rename(category, "Science")

        assertThat(listOf(news, duplicate).map(::storedSlug))
            .containsExactlyInAnyOrder("science-news", "science-news-2")
        assertThat(storedSlug(unrelated)).isEqualTo("food-news")
    }

    @Test
    fun `reads only the dependents of the updated entity`() {
        val category = persist(Category("Tech"))
        persist(Article(category, "News"))
        persist(Article(persist(Category("Food")), "News"))

        val loaded = inTransaction {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.flush()
            entityManager.unwrap(Session::class.java).statistics.entityCount
        }

        assertThat(loaded).describedAs("the category and its article").isEqualTo(2)
    }

    @Test
    fun `rolls back together with the update that triggered it`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        transaction.executeWithoutResult {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.flush()
            it.setRollbackOnly()
        }

        assertThat(storedSlug(article)).isEqualTo("tech-news")
    }

    @Test
    fun `an error during the refresh reaches the caller and undoes the update`() {
        val category = persist(Category("Tech"))
        persist(Article(category, "News"))
        withoutArticles {
            assertThatThrownBy { rename(category, "Science") }
                .hasStackTraceContaining("relation \"articles\" does not exist")
        }

        assertThat(inTransaction { entityManager.find(Category::class.java, category.id).name }).isEqualTo("Tech")
    }

    @Test
    fun `an update outside the slug source does not query for dependents`() {
        val category = persist(Category("Tech"))
        persist(Article(category, "News"))
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics
        statistics.isStatisticsEnabled = true
        try {
            statistics.clear()
            update(Category::class.java, category.id) { it.description = "changed" }
            // Only LabelledArticle: Hibernate cannot tell whether its computed source property changed.
            assertThat(statistics.queryExecutionCount).isEqualTo(1)

            statistics.clear()
            rename(category, "Science")
            assertThat(statistics.queryExecutionCount).isGreaterThan(1)
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }

    @Test
    fun `refreshes a slug whose column is not named after its property`() {
        val category = persist(Category("Tech"))
        val guides = listOf("en", "tr").map { persist(Guide(it, category, "News")) }

        rename(category, "Science")

        assertThat(guides.map(::storedSlug)).containsExactly("science-news", "science-news")
    }

    @Test
    fun `refreshes dependents whose name in queries is not the one of their class`() {
        val category = persist(Category("Tech"))
        val nested = persist(Newsroom.Dispatch(category, "News"))
        val renamed = persist(Circular(category, "News"))

        rename(category, "Science")

        assertThat(listOf(nested, renamed).map(::storedSlug)).containsExactly("science-news", "science-news")
    }

    @Test
    fun `respects a composite unique constraint`() {
        val category = persist(Category("Tech"))
        val translations = listOf("en", "tr").map { persist(ArticleTranslation(it, category, "News")) }

        rename(category, "Science")

        assertThat(translations.map(::storedSlug)).containsExactly("science-news", "science-news")
    }

    @Test
    fun `keeps manual slugs`() {
        val category = persist(Category("Tech"))
        val manual = persist(Article(category, "News").apply { slug = "my-slug" })
        val generated = persist(Article(category, "News"))

        inTransaction {
            val managed = entityManager.find(Category::class.java, category.id)
            managed.name = "Biology"
            entityManager.flush()
            managed.name = "Science"
        }

        assertThat(storedSlug(manual)).isEqualTo("my-slug")
        assertThat(storedSlug(generated)).isEqualTo("science-news")
    }

    @Test
    fun `keeps manual slugs built from a computed property`() {
        val category = persist(Category("Tech"))
        assertThat(category.label).isEqualTo("Tech label")
        val manual = persist(LabelledArticle(category, "News").apply { slug = "my-slug" })
        val generated = persist(LabelledArticle(category, "News"))
        assertThat(storedSlug(generated)).isEqualTo("tech-label-news")

        rename(category, "Science")

        assertThat(storedSlug(manual)).isEqualTo("my-slug")
        assertThat(storedSlug(generated)).isEqualTo("science-label-news")
    }

    @Test
    fun `keeps a slug that another transaction changed after it was read`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        whileReading({ elsewhere { jdbc.update(ASSIGN_SLUG, "my-slug", article.id) } }) {
            rename(category, "Science")
        }

        assertThat(storedSlug(article)).isEqualTo("my-slug")
    }

    @Test
    fun `keeps a slug that another transaction assigned after it was read, even if it looks generated`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        whileReading({ elsewhere { update(Article::class.java, article.id) { it.slug = "tech-news-2" } } }) {
            rename(category, "Science")
        }

        assertThat(storedSlug(article)).isEqualTo("tech-news-2")
    }

    @Test
    fun `follows a slug that another transaction generated from a new title after it was read`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        whileReading({ elsewhere { update(Article::class.java, article.id) { it.title = "News 2" } } }) {
            rename(category, "Science")
        }

        assertThat(storedSlug(article)).isEqualTo("science-news-2")
    }

    @Test
    fun `follows a missing slug that another transaction generated after it was read`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        allowingMissingSlugs {
            jdbc.update(ASSIGN_SLUG, null, article.id)

            inTransaction {
                entityManager.find(Article::class.java, article.id)
                elsewhere { update(Article::class.java, article.id) { it.note = "changed" } }
                entityManager.find(Category::class.java, category.id).name = "Science"
            }

            assertThat(storedSlug(article)).isEqualTo("science-news")
        }
    }

    @Test
    fun `refreshes an entity that another transaction changed elsewhere after it was read`() {
        val category = persist(Category("Tech"))
        val article = persist(VersionedArticle(category, "News"))

        whileReading({ elsewhere { jdbc.update(ASSIGN_VERSIONED_NOTE, "theirs", article.id) } }) {
            rename(category, "Science")
        }

        val stored = stored(article)
        assertThat(listOf(stored.slug, stored.note)).containsExactly("science-news", "theirs")
    }

    @Test
    fun `fails if a dependent is deleted after it was read, and succeeds on retry`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        assertThatThrownBy {
            whileReading({ elsewhere { jdbc.update(DELETE_ARTICLE, article.id) } }) { rename(category, "Science") }
        }.isInstanceOf(ConcurrencyFailureException::class.java)

        rename(category, "Science")
    }

    @Test
    fun `fails instead of overwriting a slug that changed under the lock`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        assertThatThrownBy {
            whileGenerating({ jdbc.update(ASSIGN_SLUG, "my-slug", article.id) }) {
                rename(category, "Science")
            }
        }.isInstanceOf(ConcurrencyFailureException::class.java)

        assertThat(storedSlug(article)).isEqualTo("tech-news")
    }

    @Test
    fun `an unrelated edit after a skipped refresh does not write the stale slug back`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            val managed = entityManager.find(Article::class.java, article.id)
            elsewhere { jdbc.update(ASSIGN_SLUG, "my-slug", article.id) }
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.flush()
            assertThat(managed.slug).isEqualTo("my-slug")
            managed.note = "edited"
        }

        val stored = stored(article)
        assertThat(listOf(stored.slug, stored.note)).containsExactly("my-slug", "edited")
    }

    @Test
    fun `an unrelated edit after a skipped refresh does not write the stale slug back to a versioned entity`() {
        val category = persist(Category("Tech"))
        val article = persist(VersionedArticle(category, "News"))

        inTransaction {
            val managed = entityManager.find(VersionedArticle::class.java, article.id)
            elsewhere { jdbc.update(ASSIGN_VERSIONED_SLUG, "my-slug", article.id) }
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.flush()
            assertThat(managed.slug).isEqualTo("my-slug")
            managed.note = "edited"
        }

        val stored = stored(article)
        assertThat(listOf(stored.slug, stored.note)).containsExactly("my-slug", "edited")
    }

    @Test
    fun `keeps a slug assigned in the same flush even if it looks generated`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.find(Article::class.java, article.id).apply {
                title = "Briefs"
                slug = "tech-briefs"
            }
        }

        assertThat(storedSlug(article)).isEqualTo("tech-briefs")
    }

    @Test
    fun `tells assigned from generated slugs of dependents that are new in the same flush`() {
        val category = persist(Category("Tech"))

        val (assigned, generated) = inTransaction {
            val managed = entityManager.find(Category::class.java, category.id)
            listOf(
                Article(managed, "Briefs").apply { slug = "tech-briefs" },
                Article(managed, "News")
            ).onEach(entityManager::persist).also { managed.name = "Science" }
        }

        assertThat(storedSlug(assigned)).isEqualTo("tech-briefs")
        assertThat(storedSlug(generated)).isEqualTo("science-news")
    }

    @Test
    fun `follows a slug that is regenerated in the same flush as the dependent`() {
        val section = persist(Section("Tech"))
        val story = persist(Story(section, "News"))
        assertThat(storedSlug(story)).isEqualTo("tech-news")

        inTransaction {
            // Loaded first, so Hibernate asks for its slug while the section still has the old one
            entityManager.find(Story::class.java, story.id).title = "Briefs"
            entityManager.find(Section::class.java, section.id).title = "Science"
        }

        assertThat(storedSlug(story)).isEqualTo("science-briefs")
    }

    @Test
    fun `follows a slug that is regenerated after a query that did not need a flush`() {
        val section = persist(Section("Tech"))
        val story = persist(Story(section, "News"))

        inTransaction {
            entityManager.find(Story::class.java, story.id).title = "Briefs"
            entityManager.createQuery("select count(p) from Post p").singleResult
            entityManager.find(Section::class.java, section.id).title = "Science"
        }

        assertThat(storedSlug(story)).isEqualTo("science-briefs")
    }

    @Test
    fun `refreshes dependents that are lazy proxies and have no getter for the source`() {
        val author = persist(Author("Jane"))
        val essay = persist(Essay(author, "Notes"))

        inTransaction {
            val reference = entityManager.getReference(Essay::class.java, essay.id)
            entityManager.find(Author::class.java, author.id).rename("Joan")
            entityManager.flush()
            assertThat(reference.slug).isEqualTo("joan-notes")
        }

        assertThat(storedSlug(essay)).isEqualTo("joan-notes")
    }

    @Test
    fun `follows a related entity of a subclass`() {
        val author = persist(GuestAuthor("Jane"))
        val essay = persist(Essay(author, "Notes"))

        inTransaction { entityManager.find(Author::class.java, author.id).rename("Joan") }

        assertThat(storedSlug(essay)).isEqualTo("joan-notes")
    }

    @RepeatedTest(20)
    fun `crossed associations do not deadlock and follow both changes`() {
        val (tech, food) = listOf("Tech", "Food").map { persist(Category(it)) }
        val comparisons = listOf(Comparison(tech, food), Comparison(food, tech)).map(::persist)

        // The pause lets each transaction write one row before it asks for the next
        whileGenerating({ Thread.sleep(50) }) {
            concurrently(listOf({ rename(tech, "Science") }, { rename(food, "Travel") })).forEach { it.getOrThrow() }
        }

        assertThat(comparisons.map(::storedSlug)).containsExactly("science-travel", "travel-science")
    }

    /** The slugs get their suffixes in the order in which the rows are locked. Hibernate sorts the parts by name. */
    @Test
    fun `locks rows in the order of the parts of a composite identifier, whatever its text is`() {
        val keys = List(12) {
            SignatureKey(it / 6, byteArrayOf((it / 3 % 2).toByte()), InetAddress.getByName("10.0.0.${it % 3}"))
        }
        val category = persist(Category("Tech"))
        keys.reversed().forEach { persist(SignedArticle(it, category, "News")) }

        rename(category, "Science")

        val slugs = inTransaction { keys.map { entityManager.find(SignedArticle::class.java, it).permalink } }
        assertThat(slugs).isEqualTo(listOf("science-news") + (2..12).map { "science-news-$it" })
    }

    @Test
    fun `a deadlock with locks of the application is reported as retryable`() {
        val categories = List(2) { persist(Category("Tech $it")) }
        val articles = categories.map { persist(Article(it, "News")) }
        val locked = CyclicBarrier(2)

        // Each transaction holds the row that the refresh of the other one needs
        val results = concurrently(List(2) { index ->
            {
                inTransaction {
                    jdbc.queryForMap(LOCK_ARTICLE, articles[1 - index].id)
                    locked.await(10, TimeUnit.SECONDS)
                    entityManager.find(Category::class.java, categories[index].id).name = "Science $index"
                }
            }
        })

        assertThat(results.filter { it.isFailure }.map { it.exceptionOrNull() })
            .singleElement().isInstanceOf(ConcurrencyFailureException::class.java)
        categories.forEachIndexed { index, category -> rename(category, "Science $index") }
        assertThat(articles.map(::storedSlug)).containsExactly("science-0-news", "science-1-news")
    }

    @Test
    fun `increments the version of a refreshed entity`() {
        val category = persist(Category("Tech"))
        val article = persist(VersionedArticle(category, "News"))

        rename(category, "Science")

        val stored = stored(article)
        assertThat(stored.slug).isEqualTo("science-news")
        assertThat(stored.version).isEqualTo(article.version + 1)
    }

    @Test
    fun `gives a dependent without a slug one, versioned or not`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))
        val versioned = persist(VersionedArticle(category, "News"))

        allowingMissingSlugs {
            jdbc.update(ASSIGN_SLUG, null, article.id)
            jdbc.update(CLEAR_VERSIONED_SLUG, versioned.id)

            rename(category, "Science")

            assertThat(listOf(article, versioned).map(::storedSlug)).containsExactly("science-news", "science-news")
            assertThat(stored(versioned).version).isEqualTo(versioned.version + 1)
        }
    }

    @Test
    fun `fails instead of overwriting a missing slug that was assigned under the lock`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        allowingMissingSlugs {
            jdbc.update(ASSIGN_SLUG, null, article.id)

            assertThatThrownBy {
                whileGenerating({ jdbc.update(ASSIGN_SLUG, "my-slug", article.id) }) { rename(category, "Science") }
            }.isInstanceOf(ConcurrencyFailureException::class.java)
        }
    }

    @Test
    fun `fails if the version of a dependent changed under the lock`() {
        val category = persist(Category("Tech"))
        val article = persist(VersionedArticle(category, "News"))

        assertThatThrownBy {
            whileGenerating({ jdbc.update(ASSIGN_VERSIONED_NOTE, "theirs", article.id) }) {
                rename(category, "Science")
            }
        }.isInstanceOf(ConcurrencyFailureException::class.java)

        assertThat(storedSlug(article)).isEqualTo("tech-news")
    }

    @Test
    fun `refreshes only the right row, whatever the identifier looks like`() {
        val category = persist(Category("Tech"))
        val dependents = listOf("News", "Sport").flatMapIndexed { index, title ->
            listOf(
                LoanedArticle(ShelfMark("A", index), category, title),
                ShelvedArticle("A", index, category, title),
                TenantArticle("tenant-$index", 1, category, title),
                KeyedArticle("key-$index", category, title)
            )
        }.map(::persist)

        rename(category, "Science")

        val slugs = dependents.map { stored(it) }.groupBy({ it.javaClass }, { it.permalink })
        assertThat(slugs).hasSize(4).allSatisfy { _, permalinks ->
            assertThat(permalinks).containsExactly("science-news", "science-sport")
        }
    }

    @Test
    fun `keeps entities that are already loaded in step with the refreshed row`() {
        val category = persist(Category("Tech"))
        val article = persist(VersionedArticle(category, "News"))

        inTransaction {
            val managed = entityManager.find(VersionedArticle::class.java, article.id)
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.flush()
            assertThat(managed.slug).isEqualTo("science-news")
            managed.note = "changed after the refresh"
        }

        assertThat(storedSlug(article)).isEqualTo("science-news")
    }

    @Test
    fun `follows both when a related entity and its dependent change in one flush`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.find(Article::class.java, article.id).title = "Briefs"
        }

        assertThat(storedSlug(article)).isEqualTo("science-briefs")
    }

    @Test
    fun `follows both when a query flushes between the two changes`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.createQuery("select count(c) from Category c").singleResult
            entityManager.find(Article::class.java, article.id).title = "Briefs"
        }

        assertThat(storedSlug(article)).isEqualTo("science-briefs")
    }

    @Test
    fun `follows two related entities that change in one flush`() {
        val categories = listOf("Tech", "Food").map { persist(Category(it)) }
        val comparison = persist(Comparison(categories[0], categories[1]))
        assertThat(storedSlug(comparison)).isEqualTo("tech-food")

        inTransaction {
            categories.zip(listOf("Science", "Travel")).forEach { (category, name) ->
                entityManager.find(Category::class.java, category.id).name = name
            }
        }

        assertThat(storedSlug(comparison)).isEqualTo("science-travel")
    }

    @RepeatedTest(20)
    fun `needs no more connections than the transactions that trigger it`() {
        val categories = List(8) { persist(Category("Tech $it")) }
        val articles = categories.map { persist(Article(it, "News")) }

        concurrently(categories.mapIndexed { index, category -> { rename(category, "Science $index") } })
            .forEach { it.getOrThrow() }

        assertThat(articles.map(::storedSlug)).isEqualTo(List(8) { "science-$it-news" })
    }

    /** What other transactions change without the knowledge of Hibernate. */
    private companion object {
        /** Changes the slug of an article by hand. */
        const val ASSIGN_SLUG = "update articles set slug = ? where id = ?"

        /** Changes the slug of a versioned article by hand, like Hibernate would. */
        const val ASSIGN_VERSIONED_SLUG = "update versioned_articles set slug = ?, version = version + 1 where id = ?"

        /** Changes something else in a versioned article, like Hibernate would. */
        const val ASSIGN_VERSIONED_NOTE = "update versioned_articles set note = ?, version = version + 1 where id = ?"

        /** Takes the slug of a versioned article away, and leaves its version alone. */
        const val CLEAR_VERSIONED_SLUG = "update versioned_articles set slug = null where id = ?"

        /** Lets articles be stored without a slug, as in a table that is older than its slugs. */
        const val ALLOW_MISSING_SLUGS = "alter table articles alter column slug drop not null; " +
            "alter table versioned_articles alter column slug drop not null"

        /** Undoes [ALLOW_MISSING_SLUGS]. */
        const val REQUIRE_SLUGS = "alter table articles alter column slug set not null; " +
            "alter table versioned_articles alter column slug set not null"

        /** Deletes an article. */
        const val DELETE_ARTICLE = "delete from articles where id = ?"

        /** Locks an article until the end of the transaction. */
        const val LOCK_ARTICLE = "select id from articles where id = ? for update"
    }
}
