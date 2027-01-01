package com.mewebstudio.springboot.jpa.slug.kotlin

import com.mewebstudio.springboot.jpa.slug.standalone.setupWarningsFor
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.ManyToOne
import jakarta.persistence.PrePersist
import jakarta.persistence.PreUpdate
import jakarta.persistence.Table
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestConstructor

/**
 * A listener of the application that leaves the slug to the library.
 *
 * @param entityManagerFactory Passed on to the listener of the library.
 */
class DelegatingListener(entityManagerFactory: ObjectProvider<EntityManagerFactory>) {
    /** The listener of the library. */
    private val slugListener = SlugListener(entityManagerFactory)

    /**
     * Passes an entity on.
     *
     * @param entity The entity that is about to be written.
     */
    @PrePersist
    @PreUpdate
    fun beforeWrite(entity: Any) = slugListener.handle(entity)
}

/**
 * Reaches [SlugListener] only through another listener.
 *
 * @property category The related entity that the slug is built from.
 * @property title    The second part of the slug.
 */
@Entity
@Table(name = "handovers")
@EntityListeners(DelegatingListener::class)
@SlugSource("category.name", "title")
class Handover(
    @ManyToOne(fetch = FetchType.LAZY)
    var category: Category? = null,
    var title: String = ""
) : EntityWithUuid(), ISluggable, Valued {
    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(category, title)
}

/**
 * Proves that an entity can leave its slug to a listener that calls [SlugListener]. Runs in a Spring Boot context
 * against PostgreSQL, with the cascade enabled.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@ExtendWith(OutputCaptureExtension::class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CascadeTestApplication::class])
class SlugDelegationIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `starts with one warning`(output: CapturedOutput) {
        assertThat(output.setupWarningsFor(Handover::class.java)).containsExactly(
            "{} has a slug, but SlugListener is not registered for it, " +
                "only [${DelegatingListener::class.java.name}]. It gets a slug only if one of them calls " +
                "SlugListener. To make that explicit, add @EntityListeners(SlugListener::class) to the class"
        )
    }

    @Test
    fun `generates, updates and cascades`() {
        val category = persist(Category("Tech"))
        val handovers = List(2) { persist(Handover(category, "News")) }
        assertThat(handovers.map { stored(it).permalink }).containsExactly("tech-news", "tech-news-2")

        update(Handover::class.java, handovers.first().id) { it.title = "Briefs" }
        rename(category, "Science")

        assertThat(handovers.map { stored(it).permalink }).containsExactly("science-briefs", "science-news")
    }
}
