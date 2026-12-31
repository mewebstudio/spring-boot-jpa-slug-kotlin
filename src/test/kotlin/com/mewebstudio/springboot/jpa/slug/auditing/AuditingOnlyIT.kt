/*
 * An application whose only entity is wrong. Not in the package of the library: the entity scan of its integration
 * tests must not find it.
 */
package com.mewebstudio.springboot.jpa.slug.auditing

import com.mewebstudio.springboot.jpa.slug.kotlin.EnableSlug
import com.mewebstudio.springboot.jpa.slug.kotlin.ISluggable
import com.mewebstudio.springboot.jpa.slug.kotlin.Postgres
import com.mewebstudio.springboot.jpa.slug.kotlin.Slug
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugOperationException
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugSource
import com.mewebstudio.springboot.jpa.slug.standalone.WITHOUT_LISTENER
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.Id
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.annotation.Configuration
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener
import org.springframework.data.jpa.repository.config.EnableJpaAuditing
import java.time.Instant

/** Audits its entities. */
@Configuration
@EnableAutoConfiguration
@EnableJpaAuditing
@EnableSlug
class AuditingOnlyApplication

/**
 * Has the listener for auditing, but not the one for slugs.
 *
 * @property id        Assigned by the application.
 * @property title     The source of the slug.
 * @property permalink The slug.
 * @property createdAt Set by the auditing.
 */
@Entity
@EntityListeners(AuditingEntityListener::class)
class AuditedOnly(
    @Id
    var id: String = "",
    @SlugSource
    var title: String = "",
    @Slug
    var permalink: String? = null,
    @CreatedDate
    var createdAt: Instant? = null
) : ISluggable

/** Proves that the listener for auditing does not pass for one that provides slugs. */
class AuditingOnlyIT {
    @Test
    fun `an application with auditing does not start without the listener for slugs`() {
        val application = SpringApplicationBuilder(AuditingOnlyApplication::class.java)
            .web(WebApplicationType.NONE)
            .properties(Postgres.properties)

        assertThatThrownBy { application.run().close() }.satisfies({ error ->
            assertThat(generateSequence(error) { it.cause }.last())
                .isInstanceOf(SlugOperationException::class.java)
                .hasMessage(WITHOUT_LISTENER.replace("{}", AuditedOnly::class.java.name))
        })
    }
}
