package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestConstructor

/**
 * Proves that a generator registered by the application decides what a slug looks like and what counts as generated.
 * Runs in a Spring Boot context against PostgreSQL.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CustomGeneratorTestApplication::class])
class CustomGeneratorIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `applies the generator exactly once`() {
        val posts = List(2) { persist(Post("Şarj Cihazları")) }

        assertThat(posts.map(::storedSlug)).containsExactly("post-sarj-cihazlari", "post-sarj-cihazlari-2")
    }

    @Test
    fun `recognizes slugs of the generator when the source changes`() {
        val generated = persist(Post("Şarj Cihazları"))
        val suffixed = persist(Post("Şarj Cihazları"))
        val manual = persist(Post("Şarj Cihazları", slug = "sarj-cihazlari"))

        update(Post::class.java, generated.id) { it.title = "Telefon Kılıfı" }
        update(Post::class.java, suffixed.id) { it.title = "Kablo" }
        update(Post::class.java, manual.id) { it.title = "Kablo" }

        assertThat(listOf(generated, suffixed, manual).map(::storedSlug))
            .containsExactly("post-telefon-kilifi", "post-kablo", "sarj-cihazlari")
    }

    @Test
    fun `recognizes slugs of the generator in cascade updates`() {
        val category = persist(Category("Çevre"))
        val generated = persist(Article(category, "Haber"))
        val manual = persist(Article(category, "Haber").apply { slug = "cevre-haber" })

        rename(category, "Işık")

        assertThat(listOf(generated, manual).map(::storedSlug)).containsExactly("post-isik-haber", "cevre-haber")
    }
}
