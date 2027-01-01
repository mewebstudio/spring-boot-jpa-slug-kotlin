// The former interfaces have to stay as they are until they are removed in 1.0.0.
@file:Suppress("DEPRECATION")

package com.mewebstudio.springboot.jpa.slug.kotlin

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/** Proves that classes compiled against earlier versions still fit. Runs without Spring and without a database. */
class LegacyContractTest {
    /** Returns the base slug. */
    private class FormerProvider : ISlugProvider {
        /**
         * Generates a slug.
         *
         * @param entity                    Not used.
         * @param slug                      The base slug.
         * @param compositeConstraintFields Not used.
         * @return The base slug.
         */
        override fun generateSlug(
            entity: ISlugSupport<*>,
            slug: String,
            compositeConstraintFields: Map<String, Any?>
        ): String = slug
    }

    /** Returns the base slug. */
    private class NewProvider : ISluggableProvider {
        /**
         * Generates a slug.
         *
         * @param entity                    Not used.
         * @param slug                      The base slug.
         * @param compositeConstraintFields Not used.
         * @return The base slug.
         */
        override fun generateSlug(
            entity: ISluggable,
            slug: String,
            compositeConstraintFields: Map<String, Any?>
        ): String = slug
    }

    /** Other tests expect that no provider is set. */
    @AfterEach
    fun unsetProvider() = SlugRegistry.setSluggableProvider(null)

    @Test
    fun `the former interfaces keep their methods and get no others`() {
        assertThat(methodsOf(ISlugSupport::class.java)).containsExactlyInAnyOrder(
            "java.lang.Object getId()",
            "java.lang.String getSlug()",
            "void setSlug(java.lang.String)"
        )
        assertThat(methodsOf(ISlugProvider::class.java)).containsExactly(
            "java.lang.String generateSlug(${ISlugSupport::class.java.name}, java.lang.String, java.util.Map)"
        )
    }

    @Test
    fun `the registry returns the provider that was set in the same form`() {
        val former = FormerProvider()
        SlugRegistry.setSlugProvider(former)
        assertThat(SlugRegistry.getSlugProvider()).isSameAs(former)

        val new = NewProvider()
        SlugRegistry.setSluggableProvider(new)
        assertThat(SlugRegistry.getSluggableProvider()).isSameAs(new)
    }

    @Test
    fun `setting a provider back does not wrap it`() {
        val former = FormerProvider()
        SlugRegistry.setSlugProvider(former)
        SlugRegistry.setSluggableProvider(SlugRegistry.getSluggableProvider())
        assertThat(SlugRegistry.getSlugProvider()).isSameAs(former)

        val new = NewProvider()
        SlugRegistry.setSluggableProvider(new)
        SlugRegistry.setSlugProvider(SlugRegistry.getSlugProvider())
        assertThat(SlugRegistry.getSluggableProvider()).isSameAs(new)
    }

    @Test
    fun `both forms report a missing provider`() {
        SlugRegistry.setSlugProvider(FormerProvider())
        SlugRegistry.setSlugProvider(null)

        assertThatThrownBy { SlugRegistry.getSlugProvider() }.isInstanceOf(SlugOperationException::class.java)
        assertThatThrownBy { SlugRegistry.getSluggableProvider() }.isInstanceOf(SlugOperationException::class.java)
    }
}
