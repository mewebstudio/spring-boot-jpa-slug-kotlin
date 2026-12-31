package com.mewebstudio.springboot.jpa.slug.standalone

import com.mewebstudio.springboot.jpa.slug.kotlin.ISluggable
import com.mewebstudio.springboot.jpa.slug.kotlin.Slug
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugListener
import com.mewebstudio.springboot.jpa.slug.kotlin.SlugMappings
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.Id
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.bytecode.enhance.spi.DefaultEnhancementContext
import org.hibernate.bytecode.internal.bytebuddy.BytecodeProviderImpl
import org.hibernate.engine.spi.SelfDirtinessTracker
import org.junit.jupiter.api.Test

/**
 * An ordinary entity. The test adds the change tracking.
 *
 * @property id        Assigned by the application.
 * @property permalink The slug.
 */
@Entity
@EntityListeners(SlugListener::class)
class Tracked(
    @Id
    var id: String = "",
    @Slug
    var permalink: String? = null
) : ISluggable

/**
 * Proves that a generated slug is written even if the entity has enhanced bytecode: it then tells Hibernate itself what
 * has changed. Runs without Spring and without a database.
 */
class EnhancedEntityTest {
    /** Loads [Tracked] the way Hibernate's build plugins and load-time weaving change it. */
    private class EnhancingClassLoader : ClassLoader(Tracked::class.java.classLoader) {
        /**
         * Loads the entity itself, and leaves every other class to the parent.
         *
         * @param name    The name of the class.
         * @param resolve Whether to link the class.
         * @return The class.
         */
        override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name == Tracked::class.java.name) findLoadedClass(name) ?: enhance(name)
            else super.loadClass(name, resolve)

        /**
         * Adds the change tracking to a class.
         *
         * @param name The name of the class.
         * @return The changed class.
         */
        private fun enhance(name: String): Class<*> {
            val original = getResourceAsStream("${name.replace('.', '/')}.class").use { it!!.readBytes() }
            val enhanced: ByteArray = BytecodeProviderImpl().getEnhancer(DefaultEnhancementContext())!!
                .enhance(name, original)!!
            return defineClass(name, enhanced, 0, enhanced.size)
        }
    }

    @Test
    fun `a generated slug counts as a change`() {
        withSessionFactory(EnhancingClassLoader().loadClass(Tracked::class.java.name)) { factory ->
            val entity = factory.metamodel.entities.single().javaType.getDeclaredConstructor().newInstance()
            assertThat(entity).isInstanceOf(SelfDirtinessTracker::class.java)

            SlugMappings.of(factory).setSlug(entity as ISluggable, "hello-world")

            assertThat((entity as SelfDirtinessTracker).`$$_hibernate_getDirtyAttributes`())
                .containsExactly("permalink")
        }
    }
}
