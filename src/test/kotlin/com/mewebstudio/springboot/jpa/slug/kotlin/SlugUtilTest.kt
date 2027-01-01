package com.mewebstudio.springboot.jpa.slug.kotlin

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** Proves that [SlugUtil] uses the generator that was set, and complains without one. The generator is a mock. */
@DisplayName("SlugUtil Test Suite")
class SlugUtilTest {
    /** Stands in for the generator of the application. */
    private val slugGenerator: ISlugGenerator = mock(ISlugGenerator::class.java)

    @Test
    @DisplayName("Test generate with valid input")
    fun `test generate with valid input`() {
        // Given
        val input = "Hello World! This is a test."
        val expectedSlug = "hello-world-this-is-a-test"

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(expectedSlug)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNotNull(generatedSlug)
        assertEquals(expectedSlug, generatedSlug)
        verify(slugGenerator).generate(input)
    }

    @Test
    @DisplayName("Test generate with null input")
    fun `test generate with null input`() {
        // Given
        val input: String? = null

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(null)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNull(generatedSlug)
        verify(slugGenerator).generate(input)
    }

    @Test
    @DisplayName("Test generate with empty input")
    fun `test setGenerator with null generator`() {
        // Given
        val exception = assertThrows<SlugOperationException> {
            SlugUtil.setGenerator(null)
        }

        // Then
        assertEquals("SlugGenerator cannot be null", exception.message)
    }

    @Test
    @DisplayName("Test generate with empty input")
    fun `test getGenerator when generator is not set`() {
        // Given
        resetSlugUtil()

        // When
        val exception = assertThrows<SlugOperationException> {
            SlugUtil.getGenerator()
        }

        // Then
        assertEquals("SlugGenerator not set", exception.message)
    }

    @Test
    @DisplayName("Test generate with valid input")
    fun `test generate with empty string`() {
        // Given
        val input = ""
        val expectedSlug = ""

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(expectedSlug)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNotNull(generatedSlug)
        assertEquals(expectedSlug, generatedSlug)
        verify(slugGenerator).generate(input)
    }

    @Test
    @DisplayName("Test generate with valid input")
    fun `test generate with special characters input`() {
        // Given
        val input = "Hello @World! #Test$"
        val expectedSlug = "hello-world-test"

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(expectedSlug)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNotNull(generatedSlug)
        assertEquals(expectedSlug, generatedSlug)
        verify(slugGenerator).generate(input)
    }

    @Test
    @DisplayName("Test generate with valid input")
    fun `test generate with multiple spaces`() {
        // Given
        val input = "Hello    World     Test"
        val expectedSlug = "hello-world-test"

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(expectedSlug)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNotNull(generatedSlug)
        assertEquals(expectedSlug, generatedSlug)
        verify(slugGenerator).generate(input)
    }

    @Test
    @DisplayName("Test generate with invalid input")
    fun `test generate with mixed case input`() {
        // Given
        val input = "Hello WORLD"
        val expectedSlug = "hello-world"

        // When
        SlugUtil.setGenerator(slugGenerator)
        `when`(slugGenerator.generate(input)).thenReturn(expectedSlug)

        val generatedSlug = SlugUtil.generate(input)

        // Then
        assertNotNull(generatedSlug)
        assertEquals(expectedSlug, generatedSlug)
        verify(slugGenerator).generate(input)
    }

    /** Takes the generator away again: it belongs to the whole JVM. */
    private fun resetSlugUtil() {
        val field = SlugUtil::class.java.getDeclaredField("generator")
        field.isAccessible = true
        field.set(null, null)
    }
}
