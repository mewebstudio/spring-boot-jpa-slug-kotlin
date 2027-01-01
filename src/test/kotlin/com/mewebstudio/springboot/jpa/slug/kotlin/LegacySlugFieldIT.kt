// The former annotation has to keep working until it is removed in 1.0.0.
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.kotlin

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestConstructor

/**
 * The former annotation on a property.
 *
 * @property id   Assigned by the application.
 * @property name The source of the slug, and part of the slugs of its products.
 * @property slug The slug.
 */
@Entity
@Table(name = "legacy_brands")
@EntityListeners(SlugListener::class)
class LegacyBrand(
    @Id
    override var id: String = "",
    @SlugField
    var name: String = "",
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : ISlugSupport<String>, Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, name)
}

/**
 * The former annotation on the class, with a path into a related entity and a separator.
 *
 * @property id    Assigned by the application.
 * @property brand The related entity that the slug is built from.
 * @property model The second part of the slug.
 * @property slug  The slug.
 */
@Entity
@Table(name = "legacy_products")
@EntityListeners(SlugListener::class)
@SlugField("brand.name", "model", separator = " by ")
class LegacyProduct(
    @Id
    override var id: String = "",
    @ManyToOne(fetch = FetchType.LAZY)
    var brand: LegacyBrand? = null,
    var model: String = "",
    /** Without effect: the annotation of the class has priority. */
    @SlugField
    var note: String = "note",
    @Column(unique = true, nullable = false)
    override var slug: String? = null
) : ISlugSupport<String>, Valued {
    /** @return What the application has set, apart from the slug. */
    override fun values() = listOf(id, brand, model, note)
}

/**
 * Proves that entities that still use `@SlugField` behave as before. Runs in a Spring Boot context against PostgreSQL.
 *
 * @param entityManagerFactory The factory of the application under test.
 * @param jdbc                 Reads and changes rows without Hibernate.
 */
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@SpringBootTest(classes = [CascadeTestApplication::class])
class LegacySlugFieldIT(
    entityManagerFactory: EntityManagerFactory,
    jdbc: JdbcTemplate
) : SlugIntegrationTest(entityManagerFactory, jdbc) {
    @Test
    fun `builds the slug from an annotated property`() {
        val brand = persist(LegacyBrand("b-1", "Hello World"))
        assertThat(stored(brand).slug).isEqualTo("hello-world")

        update(LegacyBrand::class.java, brand.id) { it.name = "Goodbye World" }

        assertThat(stored(brand).slug).isEqualTo("goodbye-world")
    }

    @Test
    fun `builds the slug from the properties named on the class, and cascades`() {
        val brand = persist(LegacyBrand("b-1", "Acme"))
        val product = persist(LegacyProduct("p-1", brand, "Rocket"))
        assertThat(stored(product).slug).isEqualTo("acme-by-rocket")

        update(LegacyBrand::class.java, brand.id) { it.name = "Apex" }

        assertThat(stored(product).slug).isEqualTo("apex-by-rocket")
    }
}
