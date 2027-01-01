package com.mewebstudio.springboot.jpa.slug.kotlin

import org.springframework.context.annotation.Import
import kotlin.reflect.KClass

/**
 * Enables automatic slug generation in a Spring Boot application.
 *
 * This annotation imports [SlugAutoConfiguration] into the Spring application context. The [DefaultSlugGenerator] is
 * used unless you name your own implementation of [ISlugGenerator].
 *
 * Example:
 * ```kotlin
 * @EnableSlug(generator = CustomSlugGenerator::class)
 * @SpringBootApplication
 * class MyApplication
 *
 * fun main(args: Array<String>) {
 *     runApplication<MyApplication>(*args)
 * }
 * ```
 *
 * @see ISlugGenerator
 * @see DefaultSlugGenerator
 * @see SlugAutoConfiguration
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Import(SlugAutoConfiguration::class)
annotation class EnableSlug(
    /**
     * Specifies the custom slug generator class to use.
     * If not provided, no custom slug generation logic is applied.
     *
     * @return the class implementing [ISlugGenerator]
     */
    val generator: KClass<out ISlugGenerator> = DefaultSlugGenerator::class,

    /**
     * Refreshes the slugs of dependent entities when a related entity changes, see [SlugCascadeListener].
     * Off by default.
     *
     * @return true to enable cascade updates
     */
    val cascade: Boolean = false
)
