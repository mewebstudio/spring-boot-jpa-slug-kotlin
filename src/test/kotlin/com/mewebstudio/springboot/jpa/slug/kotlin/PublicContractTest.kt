package com.mewebstudio.springboot.jpa.slug.kotlin

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/**
 * Describes the methods of an interface, all of which have to be abstract.
 *
 * @param type The interface.
 * @return One line per method, with the types that are in the class file.
 */
internal fun methodsOf(type: Class<*>): List<String> = type.declaredMethods
    .onEach { assertThat(Modifier.isAbstract(it.modifiers)).isTrue() }
    .map { method -> "${method.returnType.name} ${method.name}(${method.parameterTypes.joinToString { it.name }})" }

/**
 * Pins the methods of the interfaces that applications implement. A changed or additional method breaks the
 * implementations that are compiled already.
 */
class PublicContractTest {
    @Test
    fun `the marker interface asks for nothing`() {
        assertThat(methodsOf(ISluggable::class.java)).isEmpty()
    }

    @Test
    fun `a provider and a generator need one method each`() {
        assertThat(methodsOf(ISlugGenerator::class.java))
            .containsExactly("java.lang.String generate(java.lang.String)")
        assertThat(methodsOf(ISluggableProvider::class.java)).containsExactly(
            "java.lang.String generateSlug(${ISluggable::class.java.name}, java.lang.String, java.util.Map)"
        )
    }
}
