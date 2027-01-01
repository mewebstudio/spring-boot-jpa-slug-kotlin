package com.mewebstudio.springboot.jpa.slug.kotlin

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Proves which values can be part of a slug, and what happens to the others. Runs without Spring and without a
 * database.
 */
@DisplayName("SlugListener Test Suite")
class SlugListenerTest {
    /**
     * Reads a value the way the library reads a slug source.
     *
     * @param value The value.
     * @return Its text, or null if it cannot be part of a slug.
     */
    private fun textOf(value: Any?): String? = SlugListener.resolveFieldByPath(Pair(value, null), "first")

    @Test
    @DisplayName("Should convert simple values to text")
    fun `test resolveFieldByPath with simple values`() {
        val uuid = UUID.randomUUID()

        assertEquals("text", textOf("text"))
        assertEquals("42", textOf(42L))
        assertEquals("1000", textOf(BigDecimal("1E+3")))
        assertEquals("true", textOf(true))
        assertEquals("EBOOK", textOf(EditionFormat.EBOOK))
        assertEquals("2026-01-31", textOf(LocalDate.of(2026, 1, 31)))
        assertEquals(uuid.toString(), textOf(uuid))
    }

    @Test
    @DisplayName("Should skip null and values without a text form")
    fun `test resolveFieldByPath with unsupported values`() {
        assertNull(textOf(null))
        assertNull(textOf(listOf("a", "b")))
        assertNull(textOf(Category("Tech")))
    }

    @Test
    @DisplayName("Should fail for an unknown property")
    fun `test resolveFieldByPath with unknown property`() {
        assertThrows<SlugOperationException> { SlugListener.resolveFieldByPath(Category("Tech"), "missing") }
    }
}
