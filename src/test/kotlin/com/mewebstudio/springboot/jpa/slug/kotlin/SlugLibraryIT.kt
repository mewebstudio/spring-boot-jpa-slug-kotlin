package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.Session
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate

/**
 * Runs the library in a Spring Boot context against PostgreSQL, with the listener declared exactly as the README
 * documents. Proves how slugs are generated, kept and made unique without the cascade.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 * @property slugConfiguration Offers the check for existing slugs.
 */
@SpringBootTest(classes = [SlugTestApplication::class])
class SlugLibraryIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate,
    private val slugConfiguration: SlugAutoConfiguration
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `generates the slug on insert with a database-generated id`() {
        val post = persist(Post("Hello World"))

        assertThat(post.id).isNotNull()
        assertThat(storedSlug(post)).isEqualTo("hello-world")
    }

    @Test
    fun `adds a numeric suffix to duplicates`() {
        val slugs = List(3) { storedSlug(persist(Post("Hello World"))) }

        assertThat(slugs).containsExactly("hello-world", "hello-world-2", "hello-world-3")
    }

    @Test
    fun `keeps a preset slug on insert when the database generates the id`() {
        val post = persist(Post("Hello World", slug = "my-slug"))

        assertThat(storedSlug(post)).isEqualTo("my-slug")
    }

    @Test
    fun `keeps a preset slug on insert when the application assigns the id`() {
        val post = persist(AssignedPost("a-1", "Hello World", slug = "my-slug"))

        assertThat(storedSlug(post)).isEqualTo("my-slug")
    }

    @Test
    fun `treats an empty slug as missing`() {
        val post = persist(Post("Hello World", slug = ""))

        assertThat(storedSlug(post)).isEqualTo("hello-world")
    }

    @Test
    fun `keeps a preset slug when a later update does not touch the source`() {
        val post = persist(Post("Hello World", slug = "my-slug"))

        update(Post::class.java, post.id) { it.note = "changed" }

        assertThat(storedSlug(post)).isEqualTo("my-slug")
    }

    @Test
    fun `keeps a suffixed slug when a later update does not touch the source`() {
        val first = persist(Post("Hello World"))
        val second = persist(Post("Hello World"))
        jdbc.update("delete from posts where id = ?", first.id)

        update(Post::class.java, second.id) { it.note = "changed" }

        assertThat(storedSlug(second)).isEqualTo("hello-world-2")
    }

    @Test
    fun `regenerates the slug when the source changes`() {
        val post = persist(Post("Hello World"))

        update(Post::class.java, post.id) { it.title = "Goodbye World" }

        assertThat(storedSlug(post)).isEqualTo("goodbye-world")
    }

    @Test
    fun `regenerates a suffixed slug when the source changes`() {
        persist(Post("Hello World"))
        val post = persist(Post("Hello World"))

        update(Post::class.java, post.id) { it.title = "Goodbye World" }

        assertThat(storedSlug(post)).isEqualTo("goodbye-world")
    }

    @ParameterizedTest
    @ValueSource(strings = ["my-slug", "hello-world-tour", "hello-world-1000001"])
    fun `keeps a manual slug when the source changes`(slug: String) {
        val preset = persist(Post("Hello World", slug = slug))
        update(Post::class.java, preset.id) { it.title = "Goodbye World" }
        assertThat(storedSlug(preset)).isEqualTo(slug)

        val assignedLater = persist(Post("Hello World"))
        update(Post::class.java, preset.id) { it.slug = "free-the-slug" }
        update(Post::class.java, assignedLater.id) { it.slug = slug }
        update(Post::class.java, assignedLater.id) { it.title = "Goodbye World" }
        assertThat(storedSlug(assignedLater)).isEqualTo(slug)
    }

    @Test
    fun `does not collide with its own slug when the source changes to an equivalent value`() {
        val post = persist(Post("Hello World"))

        update(Post::class.java, post.id) { it.title = "Hello, World!" }

        assertThat(storedSlug(post)).isEqualTo("hello-world")
    }

    @Test
    fun `keeps a slug assigned in the same update as the source`() {
        val post = persist(Post("Hello World"))

        update(Post::class.java, post.id) {
            it.title = "Goodbye World"
            it.slug = "my-slug"
        }

        assertThat(storedSlug(post)).isEqualTo("my-slug")
    }

    @Test
    fun `regenerates the slug after it has been cleared`() {
        val post = persist(Post("Hello World", slug = "my-slug"))

        update(Post::class.java, post.id) { it.slug = null }

        assertThat(storedSlug(post)).isEqualTo("hello-world")
    }

    @Test
    fun `follows a source change made before the first flush`() {
        val post = inTransaction {
            AssignedPost("a-1", "Hello World").also {
                entityManager.persist(it)
                it.title = "Goodbye World"
            }
        }

        assertThat(storedSlug(post)).isEqualTo("goodbye-world")
    }

    /** Hibernate calls the listener before such a query, although it then writes nothing. */
    @Test
    fun `follows a source change made after a query that did not need a flush`() {
        val post = persist(Post("Hello World"))

        inTransaction {
            val managed = entityManager.find(Post::class.java, post.id)
            managed.title = "First"
            entityManager.createQuery("select count(c) from Category c").singleResult
            managed.title = "Second"
        }

        assertThat(storedSlug(post)).isEqualTo("second")
    }

    @Test
    fun `follows a source change merged from a detached entity`() {
        val post = persist(Post("Hello World"))

        post.title = "Goodbye World"
        inTransaction { entityManager.merge(post) }

        assertThat(storedSlug(post)).isEqualTo("goodbye-world")
    }

    @Test
    fun `works with an application-managed EntityManager`() {
        val generated = persist(AssignedPost("a-1", "Hello World"))
        val untouched = persist(AssignedPost("a-2", "Untouched", slug = "my-slug"))
        entityManagerFactory.createEntityManager().use { own ->
            own.transaction.begin()
            own.find(AssignedPost::class.java, generated.id).title = "Goodbye World"
            own.find(AssignedPost::class.java, untouched.id).slug = "my-second-slug"
            own.persist(AssignedPost("a-3", "New", slug = "my-third-slug"))
            own.transaction.commit()
        }

        assertThat(storedSlug(generated)).isEqualTo("goodbye-world")
        assertThat(storedSlug(untouched)).isEqualTo("my-second-slug")
        assertThat(storedSlug(AssignedPost("a-3"))).isEqualTo("my-third-slug")
    }

    @Test
    fun `finalizes a draft with its database-generated reference in the same transaction`() {
        val listing = inTransaction {
            Listing("Phone Case", slug = "draft-1").also {
                entityManager.persist(it)
                entityManager.flush()
                assertThat(it.slug).isEqualTo("draft-1")
                it.slug = SlugUtil.generate("${it.title} ${it.referenceNumber}")
            }
        }

        assertThat(listing.referenceNumber).isPositive()
        assertThat(storedSlug(listing)).isEqualTo("phone-case-${listing.referenceNumber}")

        update(Listing::class.java, listing.id) { it.slug = "my-slug" }
        update(Listing::class.java, listing.id) { it.note = "changed" }

        assertThat(storedSlug(listing)).isEqualTo("my-slug")
    }

    @Test
    fun `a reference issued by the insert does not count as a source change`() {
        val listing = inTransaction {
            Listing("Hello World", slug = "my-slug").also {
                entityManager.persist(it)
                entityManager.flush()
                it.note = "changed"
            }
        }

        assertThat(listing.referenceNumber).isPositive()
        assertThat(storedSlug(listing)).isEqualTo("my-slug")
    }

    @Test
    fun `finalizes a draft by clearing its slug once the reference is known`() {
        val listing = inTransaction {
            Listing("Phone Case", slug = "draft-1").also {
                entityManager.persist(it)
                entityManager.flush()
                it.slug = null
            }
        }

        assertThat(storedSlug(listing)).isEqualTo("phone-case-${listing.referenceNumber}")

        update(Listing::class.java, listing.id) { it.title = "Charger" }

        assertThat(storedSlug(listing)).isEqualTo("charger-${listing.referenceNumber}")
    }

    @Test
    fun `includes numbers and enums in a composite source`() {
        assertThat(storedSlug(persist(Edition("Hello World", 42, EditionFormat.EBOOK))))
            .isEqualTo("hello-world-42-ebook")
        assertThat(storedSlug(persist(Edition("Hello World")))).isEqualTo("hello-world")
    }

    @Test
    fun `accepts a numeric field-level source`() {
        assertThat(storedSlug(persist(Ticket(1001)))).isEqualTo("1001")
    }

    @Test
    fun `drops non-ASCII letters with the default generator`() {
        assertThat(storedSlug(persist(Post("Şarj Cihazları")))).isEqualTo("arj-cihazlar")
    }

    @Test
    fun `scopes uniqueness to a composite unique constraint`() {
        assertThat(storedSlug(persist(Translation("en", "Hello World")))).isEqualTo("hello-world")
        assertThat(storedSlug(persist(Translation("tr", "Hello World")))).isEqualTo("hello-world")
        assertThat(storedSlug(persist(Translation("en", "Hello World")))).isEqualTo("hello-world-2")
    }

    @Test
    fun `finds the slug in a column that is not named after its property`() {
        val category = persist(Category("Tech"))
        val guides = listOf("en", "tr", "en").map { persist(Guide(it, category, "News")) }

        assertThat(guides.map(::storedSlug)).containsExactly("tech-news", "tech-news", "tech-news-2")
        assertThat(slugConfiguration.slugExists(Guide::class, "tech-news", null)).isTrue()
        assertThat(slugConfiguration.slugExists(Guide::class, "tech-news", null, mapOf("locale" to "de"))).isFalse()

        update(Guide::class.java, guides[2].id) { it.title = "Briefs" }
        assertThat(storedSlug(guides[2])).isEqualTo("tech-briefs")
    }

    @Test
    fun `slugExists reports existing slugs and excludes the entity itself`() {
        val post = persist(Post("Hello World"))

        assertThat(slugConfiguration.slugExists(Post::class, "Hello-World", null)).isTrue()
        assertThat(slugConfiguration.slugExists(Post::class, "hello-world", post.id)).isFalse()
        assertThat(slugConfiguration.slugExists(Post::class, "other", null)).isFalse()
        assertThat(slugConfiguration.slugExists(Post::class, " ", null)).isFalse()
    }

    @Test
    fun `slugExists propagates a query that cannot be built`() {
        assertThatThrownBy { slugConfiguration.slugExists(String::class, "hello-world", null) }
            .isInstanceOf(RuntimeException::class.java)
    }

    @Test
    fun `slugExists propagates database errors to the caller of persist`() {
        withoutTable("posts") {
            assertThatThrownBy { slugConfiguration.slugExists(Post::class, "hello-world", null) }
                .hasStackTraceContaining("relation \"posts\" does not exist")
            assertThatThrownBy { persist(Post("Hello World")) }
                .isInstanceOf(SlugOperationException::class.java)
                .hasStackTraceContaining("relation \"posts\" does not exist")
        }
    }

    @Test
    fun `moving an entity to another related entity regenerates its slug`() {
        val article = persist(Article(persist(Category("Tech")), "News"))
        val food = persist(Category("Food"))

        update(Article::class.java, article.id) {
            it.category = entityManager.getReference(Category::class.java, food.id)
        }

        assertThat(storedSlug(article)).isEqualTo("food-news")
    }

    @Test
    fun `gives entities with the same source different slugs within one transaction`() {
        val posts = List(3) { AssignedPost("a-$it", "Hello World") }

        inTransaction { posts.forEach(entityManager::persist) }

        assertThat(posts.map(::storedSlug)).containsExactly("hello-world", "hello-world-2", "hello-world-3")
    }

    @Test
    fun `does not generate a slug that a new entity in the same transaction was given by hand`() {
        val manual = AssignedPost("a-1", "Other", slug = "hello-world")
        val generated = AssignedPost("a-2", "Hello World")

        inTransaction { listOf(manual, generated).forEach(entityManager::persist) }

        assertThat(listOf(manual, generated).map(::storedSlug)).containsExactly("hello-world", "hello-world-2")
    }

    @Test
    fun `gives entities changed to the same source different slugs within one flush`() {
        val posts = List(2) { persist(AssignedPost("a-$it", "Post $it")) }

        inTransaction {
            posts.forEach { entityManager.find(AssignedPost::class.java, it.id).title = "Hello World" }
        }

        assertThat(posts.map(::storedSlug)).containsExactlyInAnyOrder("hello-world", "hello-world-2")
    }

    @Test
    fun `an entity does not compete with itself after the persistence context was cleared`() {
        inTransaction {
            entityManager.persist(AssignedPost("a-1", "Hello World"))
            entityManager.flush()
            entityManager.clear()
            entityManager.find(AssignedPost::class.java, "a-1").slug = null
        }

        assertThat(storedSlug(AssignedPost("a-1"))).isEqualTo("hello-world")
    }

    @Test
    fun `forgets the slugs of a transaction that was rolled back`() {
        // Same thread, another id, and still referenced: only the end of the transaction can free its slug
        val rolledBack = AssignedPost("a-1", "Hello World")
        transaction.executeWithoutResult {
            entityManager.persist(rolledBack)
            it.setRollbackOnly()
        }

        assertThat(storedSlug(persist(AssignedPost("a-2", "Hello World")))).isEqualTo("hello-world")
        assertThat(rolledBack.slug).isEqualTo("hello-world")
    }

    @Test
    fun `reserves the slug of a queued insert even if the entity changes afterwards`() {
        val first = AssignedPost("a-1", "Hello World")
        val second = AssignedPost("a-2", "Hello World")

        inTransaction {
            entityManager.persist(first)
            first.slug = "other"
            entityManager.persist(second)
        }

        assertThat(listOf(first, second).map(::storedSlug)).containsExactly("other", "hello-world-2")
    }

    @Test
    fun `releases the slug that was written even if the entity has another one by then`() {
        val first = AssignedPost("a-1", "Hello World")
        val second = AssignedPost("a-2", "Hello World")

        inTransaction {
            entityManager.persist(first)
            first.slug = "other"
            // Inserts the row with the generated slug, and then updates it
            entityManager.flush()
            entityManager.persist(second)
        }

        assertThat(listOf(first, second).map(::storedSlug)).containsExactly("other", "hello-world")
    }

    @Test
    fun `releases a slug once the row has been written with another one`() {
        val first = AssignedPost("a-1", "Hello World")
        val second = AssignedPost("a-2", "Hello World")

        inTransaction {
            entityManager.persist(first)
            entityManager.flush()
            first.slug = "other"
            entityManager.flush()
            entityManager.persist(second)
        }

        assertThat(listOf(first, second).map(::storedSlug)).containsExactly("other", "hello-world")
    }

    /**
     * Saves entities and reads their slugs.
     *
     * @param oneTransaction Whether all of them are saved in the same transaction, or each in its own.
     * @param entities       The entities.
     * @return The stored slugs in the same order.
     */
    private fun slugsOf(oneTransaction: Boolean, vararg entities: Slugged): List<String?> {
        if (oneTransaction) inTransaction { entities.forEach(entityManager::persist) } else entities.forEach(::persist)
        return entities.map(::storedSlug)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `shares slugs between the subclasses of a single table`(oneTransaction: Boolean) {
        assertThat(slugsOf(oneTransaction, Book("p-1", "Hello World"), Magazine("p-2", "Hello World")))
            .containsExactly("hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `shares slugs between subclasses that map the same columns on their own`(oneTransaction: Boolean) {
        val slugs = slugsOf(
            oneTransaction,
            Photo("m-1", "en", "Hello World"),
            Video("m-2", "en", "Hello World"),
            Video("m-3", "tr", "Hello World")
        )

        assertThat(slugs).containsExactly("hello-world", "hello-world-2", "hello-world")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `shares slugs between joined subclasses`(oneTransaction: Boolean) {
        assertThat(slugsOf(oneTransaction, Car("v-1", "Hello World"), Truck("v-2", "Hello World")))
            .containsExactly("hello-world", "hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `keeps slugs of entities with a mapped superclass apart`(oneTransaction: Boolean) {
        assertThat(slugsOf(oneTransaction, Painting("e-1", "Hello World"), Sculpture("e-2", "Hello World")))
            .containsExactly("hello-world", "hello-world")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `keeps slugs of subclasses with a table per class apart`(oneTransaction: Boolean) {
        assertThat(slugsOf(oneTransaction, Invoice("d-1", "Hello World"), Letter("d-2", "Hello World")))
            .containsExactly("hello-world", "hello-world")
        assertThat(storedSlug(persist(Letter("d-3", "Hello World")))).isEqualTo("hello-world-2")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `honours a unique slug that is declared on the getter`(oneTransaction: Boolean) {
        assertThat(slugsOf(oneTransaction, Leaflet("l-1", "en", "Hello World"), Leaflet("l-2", "tr", "Hello World")))
            .containsExactly("hello-world", "hello-world-2")
    }

    @Test
    fun `reads a field without a getter through a lazy association`() {
        val author = persist(Author("Jane Doe"))

        val essay = inTransaction {
            Essay(entityManager.getReference(Author::class.java, author.id), "Notes").also(entityManager::persist)
        }

        assertThat(storedSlug(essay)).isEqualTo("jane-doe-notes")
    }

    @Test
    fun `checks every unique constraint on its own`() {
        persist(Page("p-1", "en", "one", "Hello World"))

        assertThat(storedSlug(persist(Page("p-2", "en", "two", "Hello World")))).isEqualTo("hello-world-2")
        assertThat(storedSlug(persist(Page("p-3", "tr", "one", "Hello World")))).isEqualTo("hello-world-2")
        // Free again: neither a "tr" page nor a page of "two" has the plain slug
        assertThat(storedSlug(persist(Page("p-4", "tr", "two", "Hello World")))).isEqualTo("hello-world")
        assertThat(storedSlug(persist(Page("p-5", "de", "three", "Hello World")))).isEqualTo("hello-world")
    }

    @Test
    fun `scopes slugs within one transaction to the unique constraints`() {
        val pages = listOf(
            Page("p-1", "en", "one", "Hello World"),
            Page("p-2", "en", "two", "Hello World"),
            Page("p-3", "de", "three", "Hello World")
        )

        inTransaction { pages.forEach(entityManager::persist) }

        assertThat(pages.map(::storedSlug)).containsExactly("hello-world", "hello-world-2", "hello-world")
    }

    /** The race the library cannot prevent, and the retry that the README recommends for it. */
    @RepeatedTest(20)
    fun `a slug taken by a concurrent transaction fails at the unique constraint and succeeds on retry`() {
        val first = AssignedPost("a-1", "Hello World")
        val create = { persist(AssignedPost("a-2", "Hello World")) }

        assertThatThrownBy {
            inTransaction {
                val second = AssignedPost("a-2", "Hello World")
                entityManager.persist(second)
                assertThat(second.slug).isEqualTo("hello-world")
                elsewhere { persist(first) }
            }
        }.isInstanceOf(DataIntegrityViolationException::class.java)

        assertThat(storedSlug(create())).isEqualTo("hello-world-2")
        assertThat(storedSlug(first)).isEqualTo("hello-world")
    }

    @Test
    fun `reports a violated unique constraint as it is when the insert happens at once`() {
        persist(Post("Hello World"))

        assertThatThrownBy { persist(Post("Other", slug = "hello-world")) }
            .isInstanceOf(ConstraintViolationException::class.java)
    }

    @Test
    fun `follows a related entity that is changed in the same flush`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            entityManager.find(Category::class.java, category.id).name = "Science"
            entityManager.find(Article::class.java, article.id).title = "Briefs"
        }

        assertThat(storedSlug(article)).isEqualTo("science-briefs")
    }

    @Test
    fun `follows a source change next to a read-only related entity`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        inTransaction {
            val managed = entityManager.find(Article::class.java, article.id)
            entityManager.unwrap(Session::class.java).setReadOnly(managed.category, true)
            managed.title = "Briefs"
        }

        assertThat(storedSlug(article)).isEqualTo("tech-briefs")
    }

    /** Hibernate's annotations say that neither the entry nor its loaded state can be null. */
    @Test
    fun `the last written state is unknown for unmanaged and read-only entities`() {
        val post = persist(Post("Hello World"))

        inTransaction {
            val session = entityManager.unwrap(SessionImplementor::class.java)
            assertThat(session.lastWrittenState(post)).isNull()

            val managed = entityManager.find(Post::class.java, post.id).apply { title = "Changed" }
            assertThat(session.lastWrittenState(managed)).isInstanceOfSatisfying(Post::class.java) {
                assertThat(it.title).isEqualTo("Hello World")
            }

            session.setReadOnly(managed, true)
            assertThat(session.lastWrittenState(managed)).isNull()
        }
    }

    @Test
    fun `leaves dependents of a related entity alone unless cascade is enabled`() {
        val category = persist(Category("Tech"))
        val article = persist(Article(category, "News"))

        rename(category, "Science")

        assertThat(storedSlug(article)).isEqualTo("tech-news")
    }
}
