package com.mewebstudio.springboot.jpa.slug.standalone

import com.mewebstudio.springboot.jpa.slug.kotlin.EnableSlug
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugOperationException
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugWriteListener
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.SessionFactory
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.event.service.spi.EventListenerRegistry
import org.hibernate.event.spi.EventType
import org.hibernate.event.spi.PostInsertEventListener
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Configuration
import java.util.function.Supplier

/** Enables the library, but leaves JPA to the test. */
@Configuration
@EnableSlug
class SlugOnlyApplication

/**
 * Proves which [EntityManagerFactory] of the application the library uses, and what it says if it cannot tell. Runs
 * with Spring, but without a database.
 */
@ExtendWith(OutputCaptureExtension::class)
class EntityManagerFactoryTest {
    @Test
    fun `uses the only factory`() {
        withSessionFactory(Correct::class.java) { only ->
            start("any" to only)

            assertThat(isUsed(only)).isTrue()
        }
    }

    @Test
    fun `uses the primary one of two factories`() = withTwoFactories { first, second ->
        start("entityManagerFactory" to first, "other" to second, primary = setOf("other"))

        assertThat(listOf(first, second).map(::isUsed)).containsExactly(false, true)
    }

    @Test
    fun `uses the one with the usual name if none of two factories is primary`() = withTwoFactories { first, second ->
        start("other" to first, "entityManagerFactory" to second)

        assertThat(listOf(first, second).map(::isUsed)).containsExactly(false, true)
    }

    @Test
    fun `names the factories if it cannot choose one`() = withTwoFactories { first, second ->
        assertThatThrownBy { start("second" to second, "first" to first) }.rootCause()
            .isInstanceOf(SlugOperationException::class.java)
            .hasMessage(
                "spring-boot-jpa-slug-kotlin needs a bean of type jakarta.persistence.EntityManagerFactory, but " +
                    "cannot choose one of 2 [first, second]. Mark only the one whose entities get slugs with @Primary"
            )
    }

    @Test
    fun `asks for one primary factory if there are two`() = withTwoFactories { first, second ->
        assertThatThrownBy { start("first" to first, "second" to second, primary = setOf("first", "second")) }
            .rootCause()
            .isInstanceOf(SlugOperationException::class.java)
            .hasMessage(
                "spring-boot-jpa-slug-kotlin needs a bean of type jakarta.persistence.EntityManagerFactory, but " +
                    "cannot choose one of 2. Mark only the one whose entities get slugs with @Primary"
            )
    }

    @Test
    fun `names the missing factory, also in what Spring Boot prints`(output: CapturedOutput) {
        val message = "spring-boot-jpa-slug-kotlin needs a bean of type jakarta.persistence.EntityManagerFactory, " +
            "but there is none. Set up JPA, for example with spring-boot-starter-data-jpa and a data source"
        val application = SpringApplicationBuilder(SlugOnlyApplication::class.java).web(WebApplicationType.NONE)

        assertThatThrownBy { application.run().close() }.rootCause()
            .isInstanceOf(SlugOperationException::class.java)
            .hasMessage(message)

        assertThat(output).contains("Application run failed", "${SlugOperationException::class.java.name}: $message")
    }

    /**
     * Runs code with two running factories.
     *
     * @param block Receives the factories.
     */
    private fun withTwoFactories(block: (SessionFactory, SessionFactory) -> Unit) =
        withSessionFactory(Correct::class.java) { first ->
            withSessionFactory(Parent::class.java) { second -> block(first, second) }
        }

    /**
     * Starts an application with the library.
     *
     * @param factories The factories with the names of their beans.
     * @param primary   The names of the primary ones.
     */
    private fun start(vararg factories: Pair<String, SessionFactory>, primary: Set<String> = emptySet()) {
        val context = AnnotationConfigApplicationContext()
        context.register(SlugOnlyApplication::class.java)
        for ((name, factory) in factories) {
            val customizer = BeanDefinitionCustomizer { definition ->
                definition.isPrimary = name in primary
                // The test closes the factory, not the context
                definition.destroyMethodName = ""
            }
            context.registerBean(name, EntityManagerFactory::class.java, Supplier { factory }, customizer)
        }
        context.use { it.refresh() }
    }

    /**
     * Tells whether the library has set itself up for a factory.
     *
     * @param factory The factory.
     * @return True if it listens to the inserts of the factory.
     */
    private fun isUsed(factory: SessionFactory): Boolean {
        val listeners = mutableListOf<PostInsertEventListener>()
        factory.unwrap(SessionFactoryImplementor::class.java)
            .serviceRegistry
            .requireService(EventListenerRegistry::class.java)
            .getEventListenerGroup(EventType.POST_INSERT)
            .fireEventOnEachListener(listeners) { listener, all -> all.add(listener) }
        return listeners.any { it is SlugWriteListener }
    }
}
