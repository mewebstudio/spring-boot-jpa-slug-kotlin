package com.mewebstudio.springboot.jpa.slug.kotlin

import com.mewebstudio.springboot.jpa.slug.standalone.setupWarningsFor
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import jakarta.persistence.Table
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Configuration
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener
import org.springframework.data.jpa.repository.config.EnableJpaAuditing
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import org.springframework.test.context.TestConstructor

/** Audits its entities. */
@Configuration
@EnableAutoConfiguration
@EnableJpaAuditing
@EnableSlug
class AuditingTestApplication

/**
 * Brings the listener for auditing.
 *
 * @property id    Assigned by the application.
 * @property title The source of the slug.
 */
@MappedSuperclass
@EntityListeners(AuditingEntityListener::class)
abstract class Audited(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = ""
) : ISluggable, Valued {
    /** Set by the auditing. */
    @CreatedDate
    var createdAt: Instant? = null

    /** The slug. */
    @Slug
    @Column(unique = true, nullable = false)
    var permalink: String? = null

    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, title)
}

/**
 * Has the listener for slugs as well.
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "audited_notes")
@EntityListeners(SlugListener::class)
class AuditedNote(id: String = "", title: String = "") : Audited(id, title)

/**
 * Reaches the listener for slugs only through another listener of the application.
 *
 * @param id    Assigned by the application.
 * @param title The source of the slug.
 */
@Entity
@Table(name = "audited_handovers")
@EntityListeners(DelegatingListener::class)
class AuditedHandover(id: String = "", title: String = "") : Audited(id, title)

/**
 * Proves that slugs and the auditing of Spring Data work side by side. Runs in a Spring Boot context against
 * PostgreSQL.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@ExtendWith(OutputCaptureExtension::class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [AuditingTestApplication::class])
class SlugAuditingIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `warns only about the entity without the listener, and names only the listener of the application`(
        output: CapturedOutput
    ) {
        assertThat(output.setupWarningsFor(AuditedNote::class.java)).isEmpty()
        assertThat(output.setupWarningsFor(AuditedHandover::class.java)).containsExactly(
            "{} has a slug, but SlugListener is not registered for it, " +
                "only [${DelegatingListener::class.java.name}]. It gets a slug only if one of them calls " +
                "SlugListener. To make that explicit, add @EntityListeners(SlugListener::class) to the class"
        )
    }

    @Test
    fun `audits and generates slugs, directly and through another listener`() {
        val entities = listOf(
            AuditedNote("n-1", "Hello World"),
            AuditedNote("n-2", "Hello World"),
            AuditedHandover("h-1", "Hello World"),
            AuditedHandover("h-2", "Hello World")
        )
        entities.forEach(::persist)

        entities.forEach { entity -> assertThat(stored(entity).createdAt).isNotNull() }
        assertThat(entities.map { stored(it).permalink })
            .containsExactly("hello-world", "hello-world-2", "hello-world", "hello-world-2")

        update(AuditedHandover::class.java, "h-1") { it.title = "Goodbye World" }
        assertThat(stored(entities[2]).permalink).isEqualTo("goodbye-world")
    }
}
