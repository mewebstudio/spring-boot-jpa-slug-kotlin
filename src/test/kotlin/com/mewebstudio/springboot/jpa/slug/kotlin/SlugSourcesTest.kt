package com.mewebstudio.springboot.jpa.slug.kotlin

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Proves which declaration of a slug source counts, on plain objects without Spring and without a database. */
class SlugSourcesTest {
    /**
     * Annotates a property.
     *
     * @property title The annotated property.
     */
    private class Plain(@SlugSource var title: String = "Title")

    /**
     * Annotates a property that its subclasses inherit.
     *
     * @property name The annotated property.
     */
    private abstract class Base(@SlugSource var name: String = "Name")

    /**
     * Relies on the annotation of its superclass.
     *
     * @property note Not annotated.
     */
    private class Inheriting(var note: String = "Note") : Base()

    /**
     * Names the properties on the class, next to annotated ones.
     *
     * @property title Annotated, but the names on the class take priority.
     */
    @SlugSource("title", "name", separator = " by ")
    private class OnClass(@SlugSource var title: String = "Title") : Base()

    /**
     * Has the annotation on the class, but names nothing there.
     *
     * @property title The annotated property.
     */
    @SlugSource
    private class NoNames(@SlugSource var title: String = "Title")

    @Test
    fun `uses an annotated property`() {
        assertThat(SlugListener.findSlugFieldValue(Plain())).isEqualTo("Title")
    }

    @Test
    fun `uses an annotated property of a superclass`() {
        val entity = Inheriting()

        assertThat(SlugListener.findSlugFieldValue(entity)).isEqualTo("Name").isNotEqualTo(entity.note)
    }

    @Test
    fun `prefers the names on the class`() {
        val entity = OnClass()

        assertThat(SlugListener.findSlugFieldValue(entity)).isEqualTo("Title by Name").isNotEqualTo(entity.title)
    }

    @Test
    fun `falls back to the annotated property if the class names none`() {
        assertThat(SlugListener.findSlugFieldValue(NoNames())).isEqualTo("Title")
    }
}
